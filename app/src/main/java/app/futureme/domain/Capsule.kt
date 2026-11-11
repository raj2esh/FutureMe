package app.futureme.domain

import app.futureme.core.crypto.CryptoFailure
import java.time.Instant
import org.json.JSONObject

enum class CapsuleStatus { DRAFT, SEALED, READY_TO_OPEN, OPENED }

enum class CapsuleKind { GENERAL, BIRTHDAY, GRADUATION, RELATIONSHIP }

enum class Mood(val label: String) {
    HAPPY("Happy"), CALM("Calm"), HOPEFUL("Hopeful"), EXCITED("Excited"), GRATEFUL("Grateful"),
    ANXIOUS("Anxious"), SAD("Sad"), TIRED("Tired"), CONFUSED("Confused"), NOSTALGIC("Nostalgic");

    companion object {
        fun parse(s: String?): Mood? = values().firstOrNull { it.name == s }
    }
}

enum class CapsuleEvent { SEAL, BECOME_READY, OPEN }

object CapsuleStateMachine {
    /** Returns the new status or null if the transition is not allowed. */
    fun next(from: CapsuleStatus, event: CapsuleEvent): CapsuleStatus? = when (from to event) {
        CapsuleStatus.DRAFT to CapsuleEvent.SEAL -> CapsuleStatus.SEALED
        CapsuleStatus.SEALED to CapsuleEvent.BECOME_READY -> CapsuleStatus.READY_TO_OPEN
        CapsuleStatus.READY_TO_OPEN to CapsuleEvent.OPEN -> CapsuleStatus.OPENED
        else -> null
    }

    /** Status as the user should see it: a SEALED capsule whose time has come is ready even if no job ran yet. */
    fun effective(status: CapsuleStatus, deliveryAtUtc: Instant?, now: Instant): CapsuleStatus =
        if (status == CapsuleStatus.SEALED && deliveryAtUtc != null && !now.isBefore(deliveryAtUtc)) CapsuleStatus.READY_TO_OPEN else status

    /** Drafts are editable; sealed capsules only when the user allowed it at sealing; nothing after delivery. */
    fun canEdit(status: CapsuleStatus, allowEditing: Boolean): Boolean =
        status == CapsuleStatus.DRAFT || (status == CapsuleStatus.SEALED && allowEditing)

    fun canOpen(status: CapsuleStatus, deliveryAtUtc: Instant?, now: Instant): Boolean =
        effective(status, deliveryAtUtc, now) == CapsuleStatus.READY_TO_OPEN
}

/** The encrypted payload of a letter. Everything here is stored only inside the encrypted content field. */
data class LetterContent(
    val body: String = "",
    val mood: Mood? = null,
    val age: Int? = null,
    val lifeStage: String = "",
    val goals: String = "",
    val worries: String = "",
    val excitement: String = "",
    val hopeChange: String = "",
    val hopeStay: String = "",
) {
    val isBlank: Boolean
        get() = body.isBlank() && mood == null && age == null && lifeStage.isBlank() && goals.isBlank() &&
            worries.isBlank() && excitement.isBlank() && hopeChange.isBlank() && hopeStay.isBlank()

    fun toJson(): String = JSONObject()
        .put("v", 1).put("body", body).put("mood", mood?.name ?: JSONObject.NULL)
        .put("age", age ?: JSONObject.NULL).put("lifeStage", lifeStage).put("goals", goals)
        .put("worries", worries).put("excitement", excitement).put("hopeChange", hopeChange).put("hopeStay", hopeStay)
        .toString()

    companion object {
        fun fromJson(json: String): LetterContent {
            val o = JSONObject(json)
            return LetterContent(
                body = o.optString("body"),
                mood = Mood.parse(o.optString("mood", "").takeIf { !o.isNull("mood") }),
                age = if (o.isNull("age")) null else o.optInt("age"),
                lifeStage = o.optString("lifeStage"), goals = o.optString("goals"), worries = o.optString("worries"),
                excitement = o.optString("excitement"), hopeChange = o.optString("hopeChange"), hopeStay = o.optString("hopeStay"),
            )
        }

        const val MAX_BODY = 50_000
        const val MAX_TITLE = 120
    }
}

/** Why an encrypted record could not be shown. The record itself is left untouched in storage. */
sealed interface Readability {
    data object Readable : Readability
    data class Unreadable(val reason: CryptoFailure) : Readability
}

data class CapsuleSummary(
    val id: String,
    val kind: CapsuleKind,
    val title: String,
    val mood: Mood?,
    val status: CapsuleStatus,
    val createdAt: Instant,
    val sealedAt: Instant?,
    val deliveryAtUtc: Instant?,
    val originalTimezone: String?,
    val openedAt: Instant?,
    val allowEditing: Boolean,
    val readability: Readability,
    val attachmentCount: Int = 0,
    /** Draft with no title and no content: safe to discard silently. */
    val isBlankDraft: Boolean = false,
) {
    fun effectiveStatus(now: Instant) = CapsuleStateMachine.effective(status, deliveryAtUtc, now)
}

data class CapsuleDetail(val summary: CapsuleSummary, val content: LetterContent?)

/** What the editor persists. */
data class DraftEdit(val title: String, val content: LetterContent)

data class Reflection(
    val id: String,
    val capsuleId: String,
    val createdAt: Instant,
    val answers: ReflectionAnswers,
    val readable: Boolean = true,
)

/** All fields optional; users may skip any question. */
data class ReflectionAnswers(
    val turnedOutAsExpected: String = "",
    val whatChanged: String = "",
    val whatAchieved: String = "",
    val whatSurprised: String = "",
    val messageToPastSelf: String = "",
    val currentMood: Mood? = null,
    val currentLifeStage: String = "",
    /** User's own words per original goal/worry; the app never scores them. */
    val goalsNow: String = "",
    val worriesNow: String = "",
    val interpretation: String = "",
    val goalMarks: Map<String, GoalMark> = emptyMap(),
) {
    val isBlank get() = this == ReflectionAnswers()

    fun toJson(): String {
        val marks = JSONObject(); goalMarks.forEach { (k, v) -> marks.put(k, v.name) }
        return JSONObject().put("v", 1).put("expected", turnedOutAsExpected).put("changed", whatChanged)
            .put("achieved", whatAchieved).put("surprised", whatSurprised).put("toPast", messageToPastSelf)
            .put("mood", currentMood?.name ?: JSONObject.NULL).put("stage", currentLifeStage)
            .put("goalsNow", goalsNow).put("worriesNow", worriesNow).put("interp", interpretation).put("marks", marks).toString()
    }

    companion object {
        fun fromJson(json: String): ReflectionAnswers {
            val o = JSONObject(json)
            val marks = mutableMapOf<String, GoalMark>()
            o.optJSONObject("marks")?.let { m -> m.keys().forEach { k -> GoalMark.parse(m.optString(k))?.let { marks[k] = it } } }
            return ReflectionAnswers(
                o.optString("expected"), o.optString("changed"), o.optString("achieved"), o.optString("surprised"),
                o.optString("toPast"), Mood.parse(if (o.isNull("mood")) null else o.optString("mood")), o.optString("stage"),
                o.optString("goalsNow"), o.optString("worriesNow"), o.optString("interp"), marks,
            )
        }
    }
}

/** Neutral, self-reported progress markers. There is deliberately no "failed" value. */
enum class GoalMark(val label: String) {
    ACHIEVED("Achieved"), IN_PROGRESS("Still working on it"), CHANGED("My goal changed"), LET_GO("I let it go");

    companion object { fun parse(s: String?) = values().firstOrNull { it.name == s } }
}

data class DailyThought(val id: String, val text: String, val dayEpoch: Long, val createdAt: Instant)
