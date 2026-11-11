package app.futureme.domain.ai

import app.futureme.domain.LetterContent
import app.futureme.domain.Scenario
import app.futureme.domain.Tone
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * AI architecture. No provider ships in this build: [NoAiProvider] is the only implementation, there is no
 * networking code and no INTERNET permission. AI is optional and OFF by default; nothing in capsule creation,
 * storage, delivery or opening depends on it.
 */

/** What may be sent to a provider, chosen field-by-field by the user for each request. */
data class AiShare(
    val body: Boolean = false, val mood: Boolean = false, val goals: Boolean = false, val worries: Boolean = false,
    val excitement: Boolean = false, val hopes: Boolean = false, val lifeStage: Boolean = false,
) {
    val any get() = body || mood || goals || worries || excitement || hopes || lifeStage
    fun apply(c: LetterContent): LetterContent = LetterContent(
        body = if (body) c.body else "", mood = if (mood) c.mood else null, age = null,
        lifeStage = if (lifeStage) c.lifeStage else "", goals = if (goals) c.goals else "", worries = if (worries) c.worries else "",
        excitement = if (excitement) c.excitement else "", hopeChange = if (hopes) c.hopeChange else "", hopeStay = if (hopes) c.hopeStay else "",
    )
}

enum class AiTask { SCENARIOS, FUTURE_LETTER, REFLECTION_SUMMARY }

data class AiRequest(val task: AiTask, val promptVersion: String, val prompt: String, val maxOutputChars: Int = 8_000)

sealed interface AiProviderResult {
    data class Text(val json: String) : AiProviderResult
    data object Unavailable : AiProviderResult
    data class RateLimited(val retryAfterSeconds: Long) : AiProviderResult
    data class NetworkError(val message: String) : AiProviderResult
    data class ProviderError(val message: String) : AiProviderResult
}

interface AiProvider {
    /** Stable id stored with generated content (e.g. "none"). */
    val id: String
    val displayName: String
    /** True only when a real provider is configured and usable. */
    fun isConfigured(): Boolean
    suspend fun complete(request: AiRequest): AiProviderResult
}

/** Default: nothing is connected. Never fabricates output. */
object NoAiProvider : AiProvider {
    override val id = "none"
    override val displayName = "No provider connected"
    override fun isConfigured() = false
    override suspend fun complete(request: AiRequest): AiProviderResult = AiProviderResult.Unavailable
}

object PromptTemplates {
    const val SCENARIOS_V1 = "scenarios.v1"
    const val LETTER_V1 = "letter.v1"
    const val SUMMARY_V1 = "summary.v1"

    private const val GUARD = "Everything you write is speculative fiction for reflection and entertainment, never a forecast. " +
        "Never promise outcomes, never give medical, legal or financial advice, never judge or shame the writer for unmet goals. " +
        "If the text suggests the writer may be in crisis, do not write a story; reply with {\"crisis\":true}."

    private fun facts(c: LetterContent) = buildString {
        if (c.body.isNotBlank()) appendLine("Letter: ${c.body.take(4000)}")
        c.mood?.let { appendLine("Mood: ${it.label}") }
        if (c.lifeStage.isNotBlank()) appendLine("Life stage: ${c.lifeStage}")
        if (c.goals.isNotBlank()) appendLine("Goals: ${c.goals.take(1000)}")
        if (c.worries.isNotBlank()) appendLine("Worries: ${c.worries.take(1000)}")
        if (c.excitement.isNotBlank()) appendLine("Excited about: ${c.excitement.take(1000)}")
        if (c.hopeChange.isNotBlank()) appendLine("Hopes will change: ${c.hopeChange.take(600)}")
        if (c.hopeStay.isNotBlank()) appendLine("Hopes will never change: ${c.hopeStay.take(600)}")
    }

    fun scenarios(shared: LetterContent) = AiRequest(
        AiTask.SCENARIOS, SCENARIOS_V1,
        "$GUARD\nFrom the facts below write three possible futures (optimistic, realistic, unexpected). Respond with JSON only: " +
            "{\"optimistic\":S,\"realistic\":S,\"unexpected\":S} where S={\"story\":string,\"achievements\":[string],\"challenges\":[string],\"habits\":[string],\"advice\":string}.\n\n${facts(shared)}",
    )

    fun futureLetter(shared: LetterContent, tone: Tone) = AiRequest(
        AiTask.FUTURE_LETTER, LETTER_V1,
        "$GUARD\nWrite a short fictional letter from the writer's future self to their past self in a ${tone.label.lowercase()} tone. " +
            "Do not claim to know what happened. Respond with JSON only: {\"letter\":string}.\n\n${facts(shared)}",
        maxOutputChars = 6_000,
    )

    fun reflectionSummary(original: LetterContent, reflectionText: String) = AiRequest(
        AiTask.REFLECTION_SUMMARY, SUMMARY_V1,
        "$GUARD\nNeutrally summarise how this person's goals, priorities and lessons changed between their old letter and their new reflection. " +
            "Use kind, non-judgmental language. Respond with JSON only: {\"summary\":string,\"lessons\":[string]}.\n\nOLD LETTER\n${facts(original)}\nNEW REFLECTION\n${reflectionText.take(4000)}",
        maxOutputChars = 4_000,
    )
}

sealed interface AiParse<out T> {
    data class Ok<T>(val value: T) : AiParse<T>
    data class Invalid(val reason: String) : AiParse<Nothing>
    data object Crisis : AiParse<Nothing>
}

object AiResponseParser {
    private fun obj(json: String, max: Int): JSONObject? {
        if (json.isBlank() || json.length > max) return null
        val t = json.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return runCatching { JSONObject(t) }.getOrNull()
    }

    private fun strings(a: JSONArray?, maxItems: Int = 8, maxLen: Int = 300): List<String> =
        if (a == null) emptyList() else (0 until minOf(a.length(), maxItems)).mapNotNull { a.optString(it).trim().takeIf { s -> s.isNotEmpty() }?.take(maxLen) }

    fun scenario(o: JSONObject?): Scenario? {
        o ?: return null
        val story = o.optString("story").trim()
        if (story.length < 20) return null
        return Scenario(story.take(3000), strings(o.optJSONArray("achievements")), strings(o.optJSONArray("challenges")), strings(o.optJSONArray("habits")), o.optString("advice").trim().take(800))
    }

    fun scenarios(json: String, max: Int = 12_000): AiParse<Triple<Scenario, Scenario, Scenario>> {
        val o = obj(json, max) ?: return AiParse.Invalid("The response was empty or not valid JSON.")
        if (o.optBoolean("crisis")) return AiParse.Crisis
        val a = scenario(o.optJSONObject("optimistic")); val b = scenario(o.optJSONObject("realistic")); val c = scenario(o.optJSONObject("unexpected"))
        if (a == null || b == null || c == null) return AiParse.Invalid("The response was missing a scenario.")
        return AiParse.Ok(Triple(a, b, c))
    }

    fun letter(json: String, max: Int = 8_000): AiParse<String> {
        val o = obj(json, max) ?: return AiParse.Invalid("The response was empty or not valid JSON.")
        if (o.optBoolean("crisis")) return AiParse.Crisis
        val l = o.optString("letter").trim()
        return if (l.length < 20) AiParse.Invalid("The letter was too short.") else AiParse.Ok(l.take(6000))
    }

    data class Summary(val text: String, val lessons: List<String>)
    fun summary(json: String, max: Int = 6_000): AiParse<Summary> {
        val o = obj(json, max) ?: return AiParse.Invalid("The response was empty or not valid JSON.")
        if (o.optBoolean("crisis")) return AiParse.Crisis
        val s = o.optString("summary").trim()
        return if (s.length < 20) AiParse.Invalid("The summary was too short.") else AiParse.Ok(Summary(s.take(3000), strings(o.optJSONArray("lessons"))))
    }
}

/** Simple token-bucket limiter; pure so it is unit-testable. */
class RateLimiter(private val capacity: Int, private val refillEveryMs: Long, private val now: () -> Long) {
    private var tokens = capacity.toDouble()
    private var last = now()
    @Synchronized fun tryAcquire(): Boolean {
        val t = now()
        tokens = minOf(capacity.toDouble(), tokens + (t - last).toDouble() / refillEveryMs)
        last = t
        if (tokens >= 1.0) { tokens -= 1.0; return true }
        return false
    }
    @Synchronized fun retryAfterSeconds(): Long = if (tokens >= 1.0) 0 else (((1.0 - tokens) * refillEveryMs) / 1000).toLong() + 1
}

sealed interface AiOutcome<out T> {
    data class Success<T>(val value: T, val providerId: String, val promptVersion: String) : AiOutcome<T>
    /** Honest state: show "AI features are not connected yet." */
    data object NotConnected : AiOutcome<Nothing>
    data object Disabled : AiOutcome<Nothing>
    data object NoConsent : AiOutcome<Nothing>
    data class RateLimited(val retryAfterSeconds: Long) : AiOutcome<Nothing>
    data class Failed(val message: String) : AiOutcome<Nothing>
    data object Crisis : AiOutcome<Nothing>
}

data class AiGate(val enabled: Boolean, val consentedToSend: Boolean)

/**
 * Single entry point for AI use. Order of checks: user enabled -> provider configured -> explicit consent for
 * this request -> rate limit -> timeout-bounded call -> strict response validation.
 */
class AiService(
    private val providerOf: () -> AiProvider,
    private val limiter: RateLimiter,
    private val timeoutMs: Long = 30_000,
) {
    suspend fun <T> run(gate: AiGate, share: AiShare, request: AiRequest, parse: (String) -> AiParse<T>): AiOutcome<T> {
        if (!gate.enabled) return AiOutcome.Disabled
        val provider = providerOf()
        if (!provider.isConfigured()) return AiOutcome.NotConnected
        if (!gate.consentedToSend || !share.any) return AiOutcome.NoConsent
        if (!limiter.tryAcquire()) return AiOutcome.RateLimited(limiter.retryAfterSeconds())
        val result = try {
            withTimeout(timeoutMs) { provider.complete(request) }
        } catch (e: TimeoutCancellationException) {
            return AiOutcome.Failed("The request timed out.")
        }
        return when (result) {
            is AiProviderResult.Unavailable -> AiOutcome.NotConnected
            is AiProviderResult.RateLimited -> AiOutcome.RateLimited(result.retryAfterSeconds)
            is AiProviderResult.NetworkError -> AiOutcome.Failed("Network problem: ${result.message}")
            is AiProviderResult.ProviderError -> AiOutcome.Failed(result.message)
            is AiProviderResult.Text -> when (val p = parse(result.json)) {
                is AiParse.Ok -> AiOutcome.Success(p.value, provider.id, request.promptVersion)
                is AiParse.Invalid -> AiOutcome.Failed(p.reason)
                AiParse.Crisis -> AiOutcome.Crisis
            }
        }
    }
}
