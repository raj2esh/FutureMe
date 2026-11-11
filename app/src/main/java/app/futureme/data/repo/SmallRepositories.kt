package app.futureme.data.repo

import app.futureme.core.crypto.CryptoException
import app.futureme.core.crypto.FieldCipher
import app.futureme.data.db.*
import app.futureme.domain.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class ProfileRepository(private val db: FutureMeDatabase, private val clock: Clock) {
    fun observeName(): Flow<String> = db.profile().observe().map { it?.displayName.orEmpty() }
    suspend fun ensure() {
        if (db.profile().get() == null) db.profile().upsert(UserProfileEntity(UUID.randomUUID().toString(), "", clock.millis()))
    }
    suspend fun setName(name: String) {
        ensure()
        val p = db.profile().get()!!
        db.profile().upsert(p.copy(displayName = name.trim().take(40)))
    }
}

class ReflectionRepository(private val db: FutureMeDatabase, private val cipher: FieldCipher, private val clock: Clock) {
    private val dao = db.reflections()

    private fun toModel(r: ReflectionEntity): Reflection {
        val answers = cipher.decryptString(r.answersEnc, Ctx.reflection(r.id)).getOrNull()?.let { runCatching { ReflectionAnswers.fromJson(it) }.getOrNull() }
        return Reflection(r.id, r.capsuleId, Instant.ofEpochMilli(r.createdAt), answers ?: ReflectionAnswers(), readable = answers != null)
    }

    fun observeAll(): Flow<List<Reflection>> = dao.observeAll().map { it.map(::toModel) }
    fun observeFor(capsuleId: String): Flow<List<Reflection>> = dao.observeFor(capsuleId).map { it.map(::toModel) }

    /** Saves a reflection (existing id = update). Skipped questions are simply empty. */
    suspend fun save(capsuleId: String, answers: ReflectionAnswers, existingId: String? = null): String {
        val id = existingId ?: UUID.randomUUID().toString()
        val createdAt = existingId?.let { dao.all().firstOrNull { r -> r.id == it }?.createdAt } ?: clock.millis()
        dao.upsert(ReflectionEntity(id, capsuleId, cipher.encryptString(answers.toJson(), Ctx.reflection(id)), createdAt))
        return id
    }

    suspend fun delete(id: String) = dao.delete(id)
}

class ThoughtRepository(private val db: FutureMeDatabase, private val cipher: FieldCipher, private val clock: Clock, private val zone: () -> ZoneId = { ZoneId.systemDefault() }) {
    private val dao = db.thoughts()
    fun today(): Long = LocalDate.now(clock.withZone(zone())).toEpochDay()

    fun observeAll(): Flow<List<DailyThought>> = dao.observeAll().map { rows ->
        rows.mapNotNull { r ->
            cipher.decryptString(r.contentEnc, Ctx.thought(r.id)).getOrNull()?.let { DailyThought(r.id, it, r.dayEpoch, Instant.ofEpochMilli(r.createdAt)) }
        }
    }

    /** One sentence per day: saving again on the same day replaces that day's thought. */
    suspend fun saveToday(text: String): Boolean {
        val t = text.trim().replace('\n', ' ')
        if (t.isEmpty() || t.length > 280) return false
        val day = today()
        val id = dao.forDay(day)?.id ?: UUID.randomUUID().toString()
        dao.upsert(DailyThoughtEntity(id, cipher.encryptString(t, Ctx.thought(id)), day, clock.millis()))
        return true
    }

    suspend fun delete(id: String) = dao.delete(id)
}

class AiRepository(private val db: FutureMeDatabase, private val cipher: FieldCipher, private val clock: Clock) {
    private val dao = db.ai()

    fun observeLetters(): Flow<List<AiLetter>> = dao.observeLetters().map { rows ->
        rows.map { r ->
            val body = cipher.decryptString(r.bodyEnc, Ctx.letter(r.id))
            AiLetter(r.id, r.capsuleId, runCatching { Tone.valueOf(r.tone) }.getOrDefault(Tone.REALISTIC), body.getOrDefault(""), r.provider, r.promptVersion, Instant.ofEpochMilli(r.createdAt), body.isSuccess)
        }
    }

    suspend fun saveLetter(capsuleId: String, tone: Tone, body: String, provider: String, promptVersion: String, existingId: String? = null): String {
        val id = existingId ?: UUID.randomUUID().toString()
        dao.upsertLetter(AiLetterEntity(id, capsuleId, tone.name, cipher.encryptString(body, Ctx.letter(id)), provider, promptVersion, clock.millis()))
        return id
    }

    suspend fun deleteLetter(id: String) = dao.deleteLetter(id)

    private fun scenJson(s: Scenario) = JSONObject().put("story", s.story).put("ach", JSONArray(s.achievements)).put("chal", JSONArray(s.challenges)).put("hab", JSONArray(s.habits)).put("adv", s.advice).toString()
    private fun scenParse(json: String): Scenario {
        val o = JSONObject(json)
        fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        return Scenario(o.optString("story"), list("ach"), list("chal"), list("hab"), o.optString("adv"))
    }

    fun observePredictions(): Flow<List<FuturePrediction>> = dao.observePredictions().map { rows ->
        rows.map { r ->
            fun dec(part: String, b: ByteArray) = cipher.decryptString(b, Ctx.prediction(r.id, part)).getOrNull()?.let { runCatching { scenParse(it) }.getOrNull() }
            val o = dec("o", r.optimisticEnc); val re = dec("r", r.realisticEnc); val u = dec("u", r.unexpectedEnc)
            FuturePrediction(r.id, r.capsuleId, o, re, u, r.provider, r.promptVersion, Instant.ofEpochMilli(r.createdAt), o != null && re != null && u != null)
        }
    }

    suspend fun savePrediction(capsuleId: String, o: Scenario, r: Scenario, u: Scenario, provider: String, promptVersion: String): String {
        val id = UUID.randomUUID().toString()
        dao.upsertPrediction(
            PredictionEntity(
                id, capsuleId,
                cipher.encryptString(scenJson(o), Ctx.prediction(id, "o")), cipher.encryptString(scenJson(r), Ctx.prediction(id, "r")),
                cipher.encryptString(scenJson(u), Ctx.prediction(id, "u")), provider, promptVersion, clock.millis(),
            ),
        )
        return id
    }

    suspend fun deletePrediction(id: String) = dao.deletePrediction(id)
}

/** Builds the life timeline from stored timestamps. */
object Timeline {
    fun build(
        capsules: List<CapsuleSummary>, reflections: List<Reflection>, now: Instant,
    ): List<TimelineEvent> {
        val titles = capsules.associate { it.id to it.title.ifBlank { "Untitled letter" } }
        val out = mutableListOf<TimelineEvent>()
        for (c in capsules) {
            val t = titles.getValue(c.id)
            out += TimelineEvent(c.createdAt, TimelineKind.CREATED, c.id, t)
            c.sealedAt?.let { out += TimelineEvent(it, TimelineKind.SEALED, c.id, t) }
            c.deliveryAtUtc?.let { if (c.status != CapsuleStatus.DRAFT && !now.isBefore(it)) out += TimelineEvent(it, TimelineKind.DELIVERED, c.id, t) }
            c.openedAt?.let { out += TimelineEvent(it, TimelineKind.OPENED, c.id, t) }
        }
        for (r in reflections) out += TimelineEvent(r.createdAt, TimelineKind.REFLECTED, r.capsuleId, titles[r.capsuleId] ?: "A letter")
        return out.sortedByDescending { it.at }
    }
}
