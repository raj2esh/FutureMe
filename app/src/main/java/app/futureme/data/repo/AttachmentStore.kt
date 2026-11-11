package app.futureme.data.repo

import androidx.room.withTransaction
import app.futureme.core.crypto.CryptoException
import app.futureme.core.crypto.DecryptResult
import app.futureme.core.crypto.FieldCipher
import app.futureme.core.crypto.StreamCrypto
import app.futureme.data.db.AttachmentEntity
import app.futureme.data.db.FutureMeDatabase
import app.futureme.data.files.Vault
import app.futureme.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.Instant
import java.util.UUID

sealed interface AttachOutcome {
    data class Added(val attachment: Attachment) : AttachOutcome
    data class Rejected(val message: String) : AttachOutcome
    /** Storing failed; the letter and any other attachments are untouched. */
    data class Failed(val message: String) : AttachOutcome
}

class AttachmentStore(
    private val db: FutureMeDatabase,
    private val fields: FieldCipher,
    private val streams: StreamCrypto,
    private val vault: Vault,
    private val clock: Clock,
    private val viewCache: File,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val dao = db.attachments()

    fun observe(capsuleId: String): Flow<List<Attachment>> = dao.observe(capsuleId).map { rows -> rows.map(::toModel) }
    suspend fun list(capsuleId: String): List<Attachment> = dao.forCapsule(capsuleId).map(::toModel)

    private fun toModel(r: AttachmentEntity): Attachment {
        val name = fields.decryptString(r.originalFilenameEnc, Ctx.attName(r.id))
        val present = runCatching { vault.file(r.encryptedFilePath).isFile }.getOrDefault(false)
        return Attachment(
            r.id, r.capsuleId, runCatching { AttachmentType.valueOf(r.type) }.getOrDefault(AttachmentType.DOCUMENT),
            name.getOrDefault("Unreadable attachment"), r.mime, r.fileSize, Instant.ofEpochMilli(r.createdAt),
            when { !present -> AttachmentHealth.MISSING_FILE; name.isFailure -> AttachmentHealth.UNREADABLE_NAME; else -> AttachmentHealth.OK },
        )
    }

    /**
     * Encrypts [open]'s stream into the vault (temp file -> verified -> atomic rename), then records it.
     * On any error the temp file is removed and the capsule is left unchanged.
     */
    suspend fun add(capsuleId: String, type: AttachmentType, displayName: String, mime: String, declaredSize: Long, open: () -> InputStream): AttachOutcome =
        withContext(Dispatchers.IO) {
            val capsule = db.capsules().get(capsuleId) ?: return@withContext AttachOutcome.Rejected("This letter no longer exists.")
            val status = CapsuleStatus.valueOf(capsule.status)
            if (!CapsuleStateMachine.canEdit(status, capsule.allowEditing)) return@withContext AttachOutcome.Rejected("This capsule is sealed.")
            AttachmentPolicy.validate(type, mime, declaredSize.coerceAtLeast(1), dao.forCapsule(capsuleId).size)?.let { return@withContext AttachOutcome.Rejected(it) }
            val id = newId()
            val fileName = "$id.fme"
            val tmp = vault.temp(fileName)
            try {
                var plainSize = 0L
                open().use { input ->
                    val counting = object : InputStream() {
                        override fun read(): Int = input.read().also { if (it >= 0) plainSize++ }
                        override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) plainSize += it }
                    }
                    tmp.outputStream().buffered().use { streams.encrypt(counting, it, Ctx.attFile(id)) }
                }
                if (plainSize <= 0 || plainSize > AttachmentPolicy.maxBytes(type)) {
                    tmp.delete(); return@withContext AttachOutcome.Rejected(if (plainSize <= 0) "That file is empty." else "That file is too large.")
                }
                // Prove the file can be read back before we rely on it.
                var verified = 0L
                tmp.inputStream().buffered().use { streams.decryptingStream(it, Ctx.attFile(id)).use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; verified += n } } }
                check(verified == plainSize) { "verification size mismatch" }
                Files.move(tmp.toPath(), vault.file(fileName).toPath(), StandardCopyOption.ATOMIC_MOVE)
                val entity = AttachmentEntity(id, capsuleId, type.name, fileName, fields.encryptString(displayName.take(200), Ctx.attName(id)), mime, plainSize, clock.millis())
                try {
                    dao.insert(entity)
                } catch (e: Exception) {
                    vault.delete(fileName); throw e
                }
                AttachOutcome.Added(toModel(entity))
            } catch (e: CryptoException) {
                tmp.delete(); AttachOutcome.Failed("Could not encrypt the file (${e.failure}). Your letter is unchanged.")
            } catch (e: Exception) {
                tmp.delete(); AttachOutcome.Failed("Could not attach the file: ${e.message ?: e.javaClass.simpleName}. Your letter is unchanged.")
            }
        }

    /** Low-level: encrypt a stream into the vault under [id] (temp -> verify -> atomic rename). Returns plaintext size. Throws on failure. */
    suspend fun encryptIntoVault(id: String, open: () -> InputStream): Long = withContext(Dispatchers.IO) {
        val fileName = "$id.fme"
        val tmp = vault.temp(fileName)
        try {
            var size = 0L
            open().use { input ->
                val counting = object : InputStream() {
                    override fun read(): Int = input.read().also { if (it >= 0) size++ }
                    override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) size += it }
                }
                tmp.outputStream().buffered().use { streams.encrypt(counting, it, Ctx.attFile(id)) }
            }
            var verified = 0L
            tmp.inputStream().buffered().use { streams.decryptingStream(it, Ctx.attFile(id)).use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; verified += n } } }
            check(verified == size) { "verification size mismatch" }
            Files.move(tmp.toPath(), vault.file(fileName).toPath(), StandardCopyOption.ATOMIC_MOVE)
            size
        } catch (e: Exception) {
            tmp.delete(); throw e
        }
    }

    /** Streams the decrypted attachment into [out]. Throws [CryptoException] if it is damaged. */
    suspend fun readTo(att: Attachment, out: OutputStream) = withContext(Dispatchers.IO) {
        val row = dao.get(att.id) ?: throw java.io.FileNotFoundException("attachment row missing")
        vault.file(row.encryptedFilePath).inputStream().buffered().use { streams.decrypt(it, out, Ctx.attFile(att.id)) }
    }

    /** Decrypts to a short-lived cache file for viewers/players. Cleared with [clearViewCache]. */
    suspend fun decryptToCache(att: Attachment): File = withContext(Dispatchers.IO) {
        viewCache.mkdirs()
        val ext = att.displayName.substringAfterLast('.', "").filter { it.isLetterOrDigit() }.take(8)
        val f = File(viewCache, att.id + if (ext.isNotEmpty()) ".$ext" else "")
        val tmp = File(viewCache, att.id + ".tmp")
        try {
            tmp.outputStream().buffered().use { readTo(att, it) }
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            tmp.delete(); f.delete(); throw e
        }
        f
    }

    fun clearViewCache() { viewCache.listFiles()?.forEach { it.delete() } }

    suspend fun remove(att: Attachment) = withContext(Dispatchers.IO) {
        val row = dao.get(att.id) ?: return@withContext
        val capsule = db.capsules().get(row.capsuleId)
        if (capsule != null && !CapsuleStateMachine.canEdit(CapsuleStatus.valueOf(capsule.status), capsule.allowEditing)) return@withContext
        db.withTransaction { dao.delete(att.id) }
        vault.delete(row.encryptedFilePath)
    }

    /** Re-encrypts one attachment file under the current key (key rotation). Returns false if it could not be read. */
    suspend fun reencrypt(row: AttachmentEntity): Boolean = withContext(Dispatchers.IO) {
        val src = vault.file(row.encryptedFilePath)
        if (!src.isFile) return@withContext false
        val tmp = vault.temp(row.encryptedFilePath)
        try {
            src.inputStream().buffered().use { input ->
                tmp.outputStream().buffered().use { out -> streams.encrypt(streams.decryptingStream(input, Ctx.attFile(row.id)), out, Ctx.attFile(row.id)) }
            }
            tmp.inputStream().buffered().use { streams.decryptingStream(it, Ctx.attFile(row.id)).use { s -> val b = ByteArray(65536); while (s.read(b) >= 0) { } } }
            Files.move(tmp.toPath(), src.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (e: Exception) {
            tmp.delete(); false
        }
    }
}
