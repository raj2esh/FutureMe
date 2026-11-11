package app.futureme.data.repo

import androidx.room.withTransaction
import app.futureme.core.crypto.CryptoException
import app.futureme.core.crypto.CryptoFailure
import app.futureme.core.crypto.DecryptResult
import app.futureme.core.crypto.FieldCipher
import app.futureme.core.time.DeliveryPlan
import app.futureme.core.time.DeliveryPlanner
import app.futureme.core.time.PlanValidation
import app.futureme.data.db.CapsuleEntity
import app.futureme.data.db.FutureMeDatabase
import app.futureme.data.files.Vault
import app.futureme.domain.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.time.Instant
import java.util.UUID

object Ctx {
    fun title(id: String) = "capsule:$id:title"
    fun content(id: String) = "capsule:$id:content"
    fun attName(id: String) = "attachment:$id:name"
    fun attFile(id: String) = "attachment:$id:file"
    fun reflection(id: String) = "reflection:$id:answers"
    fun thought(id: String) = "thought:$id:text"
    fun letter(id: String) = "ailetter:$id:body"
    fun prediction(id: String, part: String) = "prediction:$id:$part"
}

sealed interface SaveOutcome {
    data object Saved : SaveOutcome
    data object NotFound : SaveOutcome
    data object NotEditable : SaveOutcome
    /** Existing stored text cannot be decrypted; it is left untouched rather than overwritten. */
    data class Unreadable(val reason: CryptoFailure) : SaveOutcome
    data class Invalid(val message: String) : SaveOutcome
    data class CryptoError(val reason: CryptoFailure) : SaveOutcome
}

sealed interface SealOutcome {
    data class Sealed(val capsuleId: String, val deliveryAtUtc: Instant) : SealOutcome
    data object NotFound : SealOutcome
    data object NotADraft : SealOutcome
    data object EmptyLetter : SealOutcome
    data class BadDate(val validation: PlanValidation) : SealOutcome
    data class Unreadable(val reason: CryptoFailure) : SealOutcome
    data class CryptoError(val reason: CryptoFailure) : SealOutcome
}

sealed interface OpenOutcome {
    data class Opened(val detail: CapsuleDetail) : OpenOutcome
    data object NotFound : OpenOutcome
    data class NotYet(val deliveryAtUtc: Instant) : OpenOutcome
    data class Unreadable(val reason: CryptoFailure) : OpenOutcome
}

class CapsuleRepository(
    private val db: FutureMeDatabase,
    private val cipher: FieldCipher,
    private val vault: Vault,
    private val clock: Clock,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : DeliveryStore {
    private val dao = db.capsules()
    private val attDao = db.attachments()

    // ---------- reads ----------
    fun observeSummaries(): Flow<List<CapsuleSummary>> =
        combine(dao.observeAll(), attDao.observeCounts()) { rows, counts ->
            val m = counts.associate { it.capsuleId to it.n }
            rows.map { toDetail(it, m[it.id] ?: 0).summary }
        }

    fun observeNextSealed(): Flow<CapsuleSummary?> = dao.observeNextSealed().map { it?.let { r -> toDetail(r, 0).summary } }

    fun observe(id: String): Flow<CapsuleDetail?> = dao.observe(id).map { it?.let { r -> toDetail(r, attDao.forCapsule(id).size) } }

    suspend fun get(id: String): CapsuleDetail? = dao.get(id)?.let { toDetail(it, attDao.forCapsule(id).size) }

    internal fun toDetail(r: CapsuleEntity, attachments: Int): CapsuleDetail {
        val title = cipher.decryptString(r.titleEnc, Ctx.title(r.id))
        val contentJson = cipher.decryptString(r.contentEnc, Ctx.content(r.id))
        val content = contentJson.getOrNull()?.let { runCatching { LetterContent.fromJson(it) }.getOrNull() }
        val failure = (title.exceptionOrNull() ?: contentJson.exceptionOrNull())?.let { (it as? CryptoException)?.failure ?: CryptoFailure.MALFORMED }
            ?: if (content == null) CryptoFailure.MALFORMED else null
        val summary = CapsuleSummary(
            id = r.id,
            kind = runCatching { CapsuleKind.valueOf(r.kind) }.getOrDefault(CapsuleKind.GENERAL),
            title = title.getOrNull() ?: "",
            mood = content?.mood,
            status = runCatching { CapsuleStatus.valueOf(r.status) }.getOrDefault(CapsuleStatus.DRAFT),
            createdAt = Instant.ofEpochMilli(r.createdAt),
            sealedAt = r.sealedAt?.let(Instant::ofEpochMilli),
            deliveryAtUtc = r.deliveryAtUtc?.let(Instant::ofEpochMilli),
            originalTimezone = r.originalTimezone,
            openedAt = r.openedAt?.let(Instant::ofEpochMilli),
            allowEditing = r.allowEditing,
            readability = if (failure == null) Readability.Readable else Readability.Unreadable(failure),
            attachmentCount = attachments,
            isBlankDraft = r.status == CapsuleStatus.DRAFT.name && attachments == 0 && content?.isBlank == true && title.getOrNull().isNullOrBlank(),
        )
        return CapsuleDetail(summary, content)
    }

    // ---------- writes ----------
    suspend fun createDraft(kind: CapsuleKind = CapsuleKind.GENERAL, title: String = "", content: LetterContent = LetterContent()): String {
        val id = newId()
        val now = clock.millis()
        dao.insert(
            CapsuleEntity(
                id = id, kind = kind.name,
                titleEnc = cipher.encryptString(title, Ctx.title(id)),
                contentEnc = cipher.encryptString(content.toJson(), Ctx.content(id)),
                createdAt = now, updatedAt = now, status = CapsuleStatus.DRAFT.name,
            ),
        )
        return id
    }

    suspend fun saveEdit(id: String, edit: DraftEdit): SaveOutcome {
        if (edit.title.length > LetterContent.MAX_TITLE) return SaveOutcome.Invalid("The title is too long.")
        if (edit.content.body.length > LetterContent.MAX_BODY) return SaveOutcome.Invalid("The letter is too long.")
        return try {
            db.withTransaction {
                val row = dao.get(id) ?: return@withTransaction SaveOutcome.NotFound
                val status = runCatching { CapsuleStatus.valueOf(row.status) }.getOrDefault(CapsuleStatus.OPENED)
                if (!CapsuleStateMachine.canEdit(status, row.allowEditing)) return@withTransaction SaveOutcome.NotEditable
                // Never overwrite text we cannot read.
                (cipher.decrypt(row.contentEnc, Ctx.content(id)) as? DecryptResult.Failure)?.let { return@withTransaction SaveOutcome.Unreadable(it.reason) }
                (cipher.decrypt(row.titleEnc, Ctx.title(id)) as? DecryptResult.Failure)?.let { return@withTransaction SaveOutcome.Unreadable(it.reason) }
                dao.update(
                    row.copy(
                        titleEnc = cipher.encryptString(edit.title, Ctx.title(id)),
                        contentEnc = cipher.encryptString(edit.content.toJson(), Ctx.content(id)),
                        updatedAt = clock.millis(),
                    ),
                )
                SaveOutcome.Saved
            }
        } catch (e: CryptoException) {
            SaveOutcome.CryptoError(e.failure)
        }
    }

    /** Atomically turns a draft into a sealed capsule. Any failure leaves the draft exactly as it was. */
    suspend fun seal(id: String, plan: DeliveryPlan, allowEditing: Boolean): SealOutcome {
        val now = clock.instant()
        return try {
            db.withTransaction {
                val row = dao.get(id) ?: return@withTransaction SealOutcome.NotFound
                if (CapsuleStateMachine.next(CapsuleStatus.valueOf(row.status), CapsuleEvent.SEAL) == null) return@withTransaction SealOutcome.NotADraft
                val v = DeliveryPlanner.validate(plan, now)
                if (v != PlanValidation.Valid) return@withTransaction SealOutcome.BadDate(v)
                val content = when (val r = cipher.decrypt(row.contentEnc, Ctx.content(id))) {
                    is DecryptResult.Failure -> return@withTransaction SealOutcome.Unreadable(r.reason)
                    is DecryptResult.Ok -> LetterContent.fromJson(r.plaintext.toString(Charsets.UTF_8))
                }
                if (content.isBlank) return@withTransaction SealOutcome.EmptyLetter
                val updated = dao.update(
                    row.copy(
                        status = CapsuleStatus.SEALED.name, sealedAt = now.toEpochMilli(), updatedAt = now.toEpochMilli(),
                        deliveryAtUtc = plan.deliveryAtUtc.toEpochMilli(), originalTimezone = plan.zone.id,
                        originalLocalDatetime = plan.effectiveLocal.toString(), allowEditing = allowEditing,
                    ),
                )
                check(updated == 1) { "seal update affected $updated rows" }
                SealOutcome.Sealed(id, plan.deliveryAtUtc)
            }
        } catch (e: CryptoException) {
            SealOutcome.CryptoError(e.failure)
        }
    }

    /** Opens a delivered capsule. Refuses before the delivery instant; never changes state if unreadable. */
    suspend fun open(id: String): OpenOutcome {
        val now = clock.instant()
        return db.withTransaction {
            val row = dao.get(id) ?: return@withTransaction OpenOutcome.NotFound
            val status = CapsuleStatus.valueOf(row.status)
            val delivery = row.deliveryAtUtc?.let(Instant::ofEpochMilli)
            if (status == CapsuleStatus.OPENED) return@withTransaction OpenOutcome.Opened(toDetail(row, attDao.forCapsule(id).size))
            if (!CapsuleStateMachine.canOpen(status, delivery, now)) return@withTransaction OpenOutcome.NotYet(delivery ?: now)
            val detail = toDetail(row, attDao.forCapsule(id).size)
            (detail.summary.readability as? Readability.Unreadable)?.let { return@withTransaction OpenOutcome.Unreadable(it.reason) }
            if (status == CapsuleStatus.SEALED) dao.markReady(id, now.toEpochMilli())
            dao.markOpened(id, now.toEpochMilli())
            OpenOutcome.Opened(toDetail(dao.get(id)!!, attDao.forCapsule(id).size))
        }
    }

    /** Deletes a capsule, its reflections/AI records (FK cascade) and its encrypted files. */
    suspend fun delete(id: String) {
        val files = attDao.forCapsule(id).map { it.encryptedFilePath }
        db.withTransaction { dao.delete(id) }
        files.forEach(vault::delete)
    }

    // ---------- DeliveryStore ----------
    override suspend fun markDueReady(now: Instant): List<String> = db.withTransaction {
        dao.dueSealedIds(now.toEpochMilli()).filter { dao.markReady(it, now.toEpochMilli()) == 1 }
    }

    override suspend fun unnotifiedReady(): List<String> = dao.unnotifiedReadyIds()
    override suspend fun claimNotification(id: String, now: Instant) = dao.claimNotification(id, now.toEpochMilli()) == 1
    override suspend fun releaseNotification(id: String) = dao.releaseNotification(id)
    override suspend fun sealedDeliveries(): List<Pair<String, Instant>> =
        dao.sealedDeliveries().map { it.id to Instant.ofEpochMilli(it.deliveryAtUtc) }
}
