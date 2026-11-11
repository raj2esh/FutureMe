package app.futureme.data.maintenance

import androidx.room.withTransaction
import app.futureme.core.crypto.CryptoException
import app.futureme.core.crypto.CryptoFailure
import app.futureme.core.crypto.DecryptResult
import app.futureme.core.crypto.FieldCipher
import app.futureme.core.crypto.StreamCrypto
import app.futureme.data.db.*
import app.futureme.data.files.Vault
import app.futureme.data.repo.AttachmentStore
import app.futureme.data.repo.Ctx
import app.futureme.domain.AttachmentPolicy
import app.futureme.domain.AttachmentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Clock
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ExportReport(val capsules: Int, val attachments: Int, val reflections: Int, val thoughts: Int, val skippedUnreadable: Int)

sealed interface ImportOutcome {
    data class Done(val added: Int, val restoredUnreadable: Int, val skippedExisting: Int, val attachments: Int, val reflections: Int, val thoughts: Int) : ImportOutcome
    data object WrongSecret : ImportOutcome
    data object NotABackup : ImportOutcome
    data class Damaged(val detail: String) : ImportOutcome
}

/**
 * User-controlled encrypted backup. The file is useless without the passphrase/recovery key, which is never
 * stored by the app: if the secret is lost the backup cannot be opened by anyone, including us.
 */
class BackupService(
    private val db: FutureMeDatabase,
    private val cipher: FieldCipher,
    private val attachments: AttachmentStore,
    private val vault: Vault,
    private val clock: Clock,
    private val iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
    private val random: SecureRandom = SecureRandom(),
) {
    suspend fun export(out: OutputStream, secret: CharArray, mode: SecretMode): ExportReport = withContext(Dispatchers.IO) {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val key = BackupCrypto.derive(secret, salt, iterations)
        val streams = StreamCrypto(SingleKeyRing(key), random)
        BackupCrypto.writeHeader(out, mode, iterations, salt)
        var skipped = 0
        val capsules = JSONArray(); val atts = JSONArray(); val refl = JSONArray(); val thoughts = JSONArray(); val letters = JSONArray(); val preds = JSONArray()
        val attRows = mutableListOf<AttachmentEntity>()

        for (c in db.capsules().all()) {
            val title = cipher.decryptString(c.titleEnc, Ctx.title(c.id)).getOrNull()
            val content = cipher.decryptString(c.contentEnc, Ctx.content(c.id)).getOrNull()
            if (title == null || content == null) { skipped++; continue }
            capsules.put(
                JSONObject().put("id", c.id).put("kind", c.kind).put("title", title).put("content", content)
                    .put("createdAt", c.createdAt).put("updatedAt", c.updatedAt).put("status", c.status)
                    .put("sealedAt", c.sealedAt ?: JSONObject.NULL).put("deliveryAtUtc", c.deliveryAtUtc ?: JSONObject.NULL)
                    .put("tz", c.originalTimezone ?: JSONObject.NULL).put("localDt", c.originalLocalDatetime ?: JSONObject.NULL)
                    .put("readyAt", c.readyAt ?: JSONObject.NULL).put("openedAt", c.openedAt ?: JSONObject.NULL)
                    .put("allowEditing", c.allowEditing),
            )
        }
        val exportedIds = (0 until capsules.length()).map { capsules.getJSONObject(it).getString("id") }.toSet()
        for (a in db.attachments().all()) {
            val name = cipher.decryptString(a.originalFilenameEnc, Ctx.attName(a.id)).getOrNull()
            if (a.capsuleId !in exportedIds || name == null || !vault.file(a.encryptedFilePath).isFile) { skipped++; continue }
            attRows += a
            atts.put(JSONObject().put("id", a.id).put("capsuleId", a.capsuleId).put("type", a.type).put("name", name).put("mime", a.mime).put("size", a.fileSize).put("createdAt", a.createdAt))
        }
        for (r in db.reflections().all()) {
            val j = cipher.decryptString(r.answersEnc, Ctx.reflection(r.id)).getOrNull()
            if (j == null || r.capsuleId !in exportedIds) { skipped++; continue }
            refl.put(JSONObject().put("id", r.id).put("capsuleId", r.capsuleId).put("answers", j).put("createdAt", r.createdAt))
        }
        for (t in db.thoughts().all()) {
            val j = cipher.decryptString(t.contentEnc, Ctx.thought(t.id)).getOrNull()
            if (j == null) { skipped++; continue }
            thoughts.put(JSONObject().put("id", t.id).put("text", j).put("day", t.dayEpoch).put("createdAt", t.createdAt))
        }
        for (l in db.ai().allLetters()) {
            val j = cipher.decryptString(l.bodyEnc, Ctx.letter(l.id)).getOrNull()
            if (j == null || l.capsuleId !in exportedIds) { skipped++; continue }
            letters.put(JSONObject().put("id", l.id).put("capsuleId", l.capsuleId).put("tone", l.tone).put("body", j).put("provider", l.provider).put("pv", l.promptVersion).put("createdAt", l.createdAt))
        }
        for (p in db.ai().allPredictions()) {
            val o = cipher.decryptString(p.optimisticEnc, Ctx.prediction(p.id, "o")).getOrNull()
            val r = cipher.decryptString(p.realisticEnc, Ctx.prediction(p.id, "r")).getOrNull()
            val u = cipher.decryptString(p.unexpectedEnc, Ctx.prediction(p.id, "u")).getOrNull()
            if (o == null || r == null || u == null || p.capsuleId !in exportedIds) { skipped++; continue }
            preds.put(JSONObject().put("id", p.id).put("capsuleId", p.capsuleId).put("o", o).put("r", r).put("u", u).put("provider", p.provider).put("pv", p.promptVersion).put("createdAt", p.createdAt))
        }
        val data = JSONObject().put("format", 1).put("app", "app.futureme").put("exportedAt", clock.millis())
            .put("capsules", capsules).put("attachments", atts).put("reflections", refl).put("thoughts", thoughts)
            .put("aiLetters", letters).put("predictions", preds)

        streams.encryptingStream(out, "backup").use { enc ->
            ZipOutputStream(enc).use { zip ->
                zip.putNextEntry(ZipEntry("data.json")); zip.write(data.toString().toByteArray()); zip.closeEntry()
                for (a in attRows) {
                    zip.putNextEntry(ZipEntry("attachments/${a.id}"))
                    attachments.readTo(attachments.list(a.capsuleId).first { it.id == a.id }, zip)
                    zip.closeEntry()
                }
            }
        }
        ExportReport(capsules.length(), atts.length(), refl.length(), thoughts.length(), skipped)
    }

    suspend fun import(input: InputStream, secret: CharArray): ImportOutcome = withContext(Dispatchers.IO) {
        val newFiles = mutableListOf<String>()
        try {
            val header = try { BackupCrypto.readHeader(input) } catch (e: CryptoException) { return@withContext ImportOutcome.NotABackup }
            val key = BackupCrypto.derive(secret, header.salt, header.iterations)
            val streams = StreamCrypto(SingleKeyRing(key), random)
            val plain = try { streams.decryptingStream(input, "backup") } catch (e: CryptoException) {
                return@withContext if (e.failure == CryptoFailure.WRONG_KEY) ImportOutcome.WrongSecret else ImportOutcome.Damaged(e.failure.name)
            }
            val zip = ZipInputStream(plain)
            var data: JSONObject? = null
            val attMeta = HashMap<String, JSONObject>()
            val restoredFiles = HashMap<String, Long>()
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "data.json") {
                    data = JSONObject(zip.readBytes().toString(Charsets.UTF_8))
                    val arr = data.getJSONArray("attachments")
                    for (i in 0 until arr.length()) arr.getJSONObject(i).let { attMeta[it.getString("id")] = it }
                } else if (entry.name.startsWith("attachments/")) {
                    val id = entry.name.removePrefix("attachments/")
                    val meta = attMeta[id] ?: continue
                    require(id.matches(Regex("[A-Za-z0-9-]{8,64}"))) { "bad attachment id" }
                    if (db.attachments().get(id) != null || db.capsules().get(meta.getString("capsuleId")).let { it != null && !wasUnreadable(it) }) continue
                    val noClose = object : FilterInputStream(zip) { override fun close() {} }
                    restoredFiles[id] = attachments.encryptIntoVault(id) { noClose }
                    newFiles += "$id.fme"
                }
            }
            val d = data ?: return@withContext ImportOutcome.NotABackup
            var added = 0; var restored = 0; var skippedExisting = 0; var attCount = 0; var reflCount = 0; var thCount = 0
            db.withTransaction {
                val capsules = d.getJSONArray("capsules")
                val usable = mutableSetOf<String>()
                for (i in 0 until capsules.length()) {
                    val o = capsules.getJSONObject(i)
                    val id = o.getString("id")
                    val existing = db.capsules().get(id)
                    val titleEnc = cipher.encryptString(o.getString("title"), Ctx.title(id))
                    val contentEnc = cipher.encryptString(o.getString("content"), Ctx.content(id))
                    when {
                        existing == null -> {
                            db.capsules().insert(
                                CapsuleEntity(
                                    id, o.getString("kind"), titleEnc, contentEnc, o.getLong("createdAt"), o.getLong("updatedAt"), o.getString("status"),
                                    o.optLongOrNull("sealedAt"), o.optLongOrNull("deliveryAtUtc"), o.optStringOrNull("tz"), o.optStringOrNull("localDt"),
                                    o.optLongOrNull("readyAt"), null, o.optLongOrNull("openedAt"), o.optBoolean("allowEditing"),
                                ),
                            )
                            added++; usable += id
                        }
                        wasUnreadable(existing) -> { db.capsules().replaceEncrypted(id, titleEnc, contentEnc); restored++; usable += id }
                        else -> skippedExisting++
                    }
                }
                val atts = d.getJSONArray("attachments")
                for (i in 0 until atts.length()) {
                    val o = atts.getJSONObject(i); val id = o.getString("id")
                    if (id !in restoredFiles || o.getString("capsuleId") !in usable) continue
                    db.attachments().insert(AttachmentEntity(id, o.getString("capsuleId"), o.getString("type"), "$id.fme", cipher.encryptString(o.getString("name"), Ctx.attName(id)), o.getString("mime"), restoredFiles.getValue(id), o.getLong("createdAt")))
                    attCount++
                }
                val refl = d.getJSONArray("reflections")
                for (i in 0 until refl.length()) {
                    val o = refl.getJSONObject(i); val id = o.getString("id")
                    if (o.getString("capsuleId") !in usable || db.reflections().all().any { it.id == id }) continue
                    db.reflections().upsert(ReflectionEntity(id, o.getString("capsuleId"), cipher.encryptString(o.getString("answers"), Ctx.reflection(id)), o.getLong("createdAt")))
                    reflCount++
                }
                val th = d.getJSONArray("thoughts")
                for (i in 0 until th.length()) {
                    val o = th.getJSONObject(i); val id = o.getString("id"); val day = o.getLong("day")
                    if (db.thoughts().forDay(day) != null) continue
                    db.thoughts().upsert(DailyThoughtEntity(id, cipher.encryptString(o.getString("text"), Ctx.thought(id)), day, o.getLong("createdAt")))
                    thCount++
                }
                val letters = d.optJSONArray("aiLetters") ?: JSONArray()
                for (i in 0 until letters.length()) {
                    val o = letters.getJSONObject(i); val id = o.getString("id")
                    if (o.getString("capsuleId") !in usable || db.ai().allLetters().any { it.id == id }) continue
                    db.ai().upsertLetter(AiLetterEntity(id, o.getString("capsuleId"), o.getString("tone"), cipher.encryptString(o.getString("body"), Ctx.letter(id)), o.getString("provider"), o.getString("pv"), o.getLong("createdAt")))
                }
                val preds = d.optJSONArray("predictions") ?: JSONArray()
                for (i in 0 until preds.length()) {
                    val o = preds.getJSONObject(i); val id = o.getString("id")
                    if (o.getString("capsuleId") !in usable || db.ai().allPredictions().any { it.id == id }) continue
                    db.ai().upsertPrediction(PredictionEntity(id, o.getString("capsuleId"), cipher.encryptString(o.getString("o"), Ctx.prediction(id, "o")), cipher.encryptString(o.getString("r"), Ctx.prediction(id, "r")), cipher.encryptString(o.getString("u"), Ctx.prediction(id, "u")), o.getString("provider"), o.getString("pv"), o.getLong("createdAt")))
                }
            }
            // files for attachments that were not recorded (skipped capsule etc.) are removed
            val recorded = db.attachments().all().map { it.encryptedFilePath }.toSet()
            newFiles.filter { it !in recorded }.forEach(vault::delete)
            ImportOutcome.Done(added, restored, skippedExisting, attCount, reflCount, thCount)
        } catch (e: CryptoException) {
            newFiles.forEach(vault::delete)
            if (e.failure == CryptoFailure.WRONG_KEY) ImportOutcome.WrongSecret else ImportOutcome.Damaged(e.failure.name)
        } catch (e: Exception) {
            newFiles.forEach(vault::delete)
            ImportOutcome.Damaged(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun wasUnreadable(c: CapsuleEntity): Boolean =
        cipher.decrypt(c.contentEnc, Ctx.content(c.id)) is DecryptResult.Failure || cipher.decrypt(c.titleEnc, Ctx.title(c.id)) is DecryptResult.Failure
}

private fun JSONObject.optLongOrNull(k: String): Long? = if (isNull(k)) null else getLong(k)
private fun JSONObject.optStringOrNull(k: String): String? = if (isNull(k)) null else getString(k)
