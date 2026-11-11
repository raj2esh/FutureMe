package app.futureme.data.maintenance

import androidx.room.withTransaction
import app.futureme.core.crypto.FieldCipher
import app.futureme.core.crypto.KeyRing
import app.futureme.core.crypto.StreamCrypto
import app.futureme.data.db.FutureMeDatabase
import app.futureme.data.files.Vault
import app.futureme.data.repo.AttachmentStore
import app.futureme.data.repo.Ctx
import app.futureme.domain.DeliveryScheduler

data class RekeyReport(
    val newKeyId: Int, val fieldsMigrated: Int, val fieldsUnreadable: Int,
    val filesMigrated: Int, val filesFailed: Int, val discardedKeys: Set<Int>,
)

/**
 * Key rotation + migration to the current envelope version. Idempotent and crash-safe: each row/file is
 * replaced atomically, unreadable items are left exactly as they are, and an old key is only discarded when
 * no stored blob or file still names it.
 */
class RekeyService(
    private val db: FutureMeDatabase,
    private val ring: KeyRing,
    private val cipher: FieldCipher,
    private val attachments: AttachmentStore,
    private val vault: Vault,
) {
    suspend fun rotateAndMigrate(): RekeyReport {
        val newKey = ring.rotate()
        return migrate(newKey.id)
    }

    private fun fileKeyId(name: String): Int? {
        val header = runCatching {
            vault.file(name).inputStream().use { input ->
                val buf = ByteArray(StreamCrypto.HEADER_SIZE); var off = 0
                while (off < buf.size) { val n = input.read(buf, off, buf.size - off); if (n < 0) break; off += n }
                buf.copyOf(off)
            }
        }.getOrNull()
        return header?.let { StreamCrypto.keyIdOf(it) }
    }

    /** Re-encrypts everything not yet under the current key (also resumes an interrupted rotation). */
    suspend fun migrate(currentId: Int = ring.current().id): RekeyReport {
        var migrated = 0; var unreadable = 0

        fun conv(blob: ByteArray, ctx: String): ByteArray? {
            if (!cipher.needsMigration(blob)) return blob
            val plain = (cipher.decrypt(blob, ctx) as? app.futureme.core.crypto.DecryptResult.Ok)?.plaintext ?: run { unreadable++; return null }
            migrated++
            return cipher.encrypt(plain, ctx)
        }

        db.withTransaction {
            for (c in db.capsules().all()) {
                val t = conv(c.titleEnc, Ctx.title(c.id)); val b = conv(c.contentEnc, Ctx.content(c.id))
                if (t != null && b != null && (!t.contentEquals(c.titleEnc) || !b.contentEquals(c.contentEnc))) db.capsules().replaceEncrypted(c.id, t, b)
            }
            for (r in db.reflections().all()) conv(r.answersEnc, Ctx.reflection(r.id))?.takeIf { !it.contentEquals(r.answersEnc) }?.let { db.reflections().replaceEncrypted(r.id, it) }
            for (t in db.thoughts().all()) conv(t.contentEnc, Ctx.thought(t.id))?.takeIf { !it.contentEquals(t.contentEnc) }?.let { db.thoughts().replaceEncrypted(t.id, it) }
            for (l in db.ai().allLetters()) conv(l.bodyEnc, Ctx.letter(l.id))?.takeIf { !it.contentEquals(l.bodyEnc) }?.let { db.ai().replaceLetter(l.id, it) }
            for (p in db.ai().allPredictions()) {
                val o = conv(p.optimisticEnc, Ctx.prediction(p.id, "o")); val r = conv(p.realisticEnc, Ctx.prediction(p.id, "r")); val u = conv(p.unexpectedEnc, Ctx.prediction(p.id, "u"))
                if (o != null && r != null && u != null) db.ai().replacePrediction(p.id, o, r, u)
            }
            for (a in db.attachments().all()) conv(a.originalFilenameEnc, Ctx.attName(a.id))?.takeIf { !it.contentEquals(a.originalFilenameEnc) }?.let { db.attachments().replaceName(a.id, it) }
        }

        var filesMigrated = 0; var filesFailed = 0
        for (a in db.attachments().all()) {
            val id = fileKeyId(a.encryptedFilePath)
            if (id == null) { filesFailed++; continue }
            if (id == currentId) continue
            if (attachments.reencrypt(a)) filesMigrated++ else filesFailed++
        }

        // What is still referenced is read back from storage, not assumed.
        val referenced = mutableSetOf<Int>()
        fun ref(b: ByteArray) { FieldCipher.keyIdOf(b)?.let { referenced += it } }
        db.capsules().all().forEach { ref(it.titleEnc); ref(it.contentEnc) }
        db.reflections().all().forEach { ref(it.answersEnc) }
        db.thoughts().all().forEach { ref(it.contentEnc) }
        db.ai().allLetters().forEach { ref(it.bodyEnc) }
        db.ai().allPredictions().forEach { ref(it.optimisticEnc); ref(it.realisticEnc); ref(it.unexpectedEnc) }
        db.attachments().all().forEach { ref(it.originalFilenameEnc); fileKeyId(it.encryptedFilePath)?.let(referenced::add) }

        val discard = ring.ids().filter { it != currentId && it !in referenced }.toSet()
        // Only discard if everything was readable: an unreadable blob might still need an old key.
        val safe = if (unreadable == 0 && filesFailed == 0) discard else emptySet()
        safe.forEach(ring::discard)
        return RekeyReport(currentId, migrated, unreadable, filesMigrated, filesFailed, safe)
    }
}

/** Permanent deletion. After removing the data the old keys are destroyed too, so any leftover bytes are unreadable. */
class DataDeletionService(
    private val db: FutureMeDatabase,
    private val ring: KeyRing,
    private val vault: Vault,
    private val attachments: AttachmentStore,
    private val scheduler: DeliveryScheduler,
) {
    suspend fun deleteEverything() {
        scheduler.cancelAll()
        db.withTransaction {
            db.capsules().deleteAll() // cascades attachments, reflections, AI records
            db.thoughts().all().forEach { db.thoughts().delete(it.id) }
        }
        vault.deleteAll()
        attachments.clearViewCache()
        val old = ring.ids()
        val fresh = ring.rotate()
        old.filter { it != fresh.id }.forEach(ring::discard)
    }
}
