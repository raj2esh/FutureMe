package app.futureme.domain.ai

import app.futureme.domain.AttachmentPolicy
import app.futureme.domain.AttachmentType
import app.futureme.domain.LetterContent
import app.futureme.domain.Mood
import app.futureme.domain.Tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AiTest {
    private class FakeProvider(var result: AiProviderResult, var configured: Boolean = true, val delayMs: Long = 0) : AiProvider {
        override val id = "fake"; override val displayName = "Fake (tests only)"
        var calls = 0
        override fun isConfigured() = configured
        override suspend fun complete(request: AiRequest): AiProviderResult { calls++; if (delayMs > 0) delay(delayMs); return result }
    }

    private val scenario = """{"story":"You wake up in a small apartment full of plants and notebooks.","achievements":["a"],"challenges":["c"],"habits":["h"],"advice":"Be kind to yourself."}"""
    private val goodScenarios = """{"optimistic":$scenario,"realistic":$scenario,"unexpected":$scenario}"""
    private val share = AiShare(body = true)
    private val gate = AiGate(enabled = true, consentedToSend = true)
    private val req = PromptTemplates.scenarios(LetterContent("hi"))

    private fun service(p: AiProvider, limiter: RateLimiter = RateLimiter(5, 1000) { 0L }, timeout: Long = 1000) = AiService({ p }, limiter, timeout)
    private fun run(s: AiService, g: AiGate = gate, sh: AiShare = share) = runBlocking { s.run(g, sh, req) { AiResponseParser.scenarios(it) } }

    @Test fun noProviderIsHonestlyNotConnected() {
        assertFalse(NoAiProvider.isConfigured())
        assertEquals(AiOutcome.NotConnected, run(service(NoAiProvider)))
        assertEquals(AiProviderResult.Unavailable, runBlocking { NoAiProvider.complete(req) })
    }

    @Test fun disabledByDefaultGate() = assertEquals(AiOutcome.Disabled, run(service(FakeProvider(AiProviderResult.Text(goodScenarios))), AiGate(false, false)))

    @Test fun requiresConsentAndSomethingToShare() {
        val p = FakeProvider(AiProviderResult.Text(goodScenarios))
        assertEquals(AiOutcome.NoConsent, run(service(p), AiGate(true, false)))
        assertEquals(AiOutcome.NoConsent, run(service(p), gate, AiShare()))
        assertEquals(0, p.calls) // nothing was sent
    }

    @Test fun successParsesAndRecordsProviderAndPromptVersion() {
        val r = run(service(FakeProvider(AiProviderResult.Text(goodScenarios)))) as AiOutcome.Success
        assertEquals("fake", r.providerId); assertEquals(PromptTemplates.SCENARIOS_V1, r.promptVersion)
    }

    @Test fun invalidAndEmptyJsonAreFailuresNotCrashes() {
        for (bad in listOf("", "   ", "not json", "{}", """{"optimistic":{}}""", "[1,2]")) {
            assertTrue("[$bad]", run(service(FakeProvider(AiProviderResult.Text(bad)))) is AiOutcome.Failed)
        }
    }

    @Test fun oversizedResponseRejected() = assertTrue(AiResponseParser.scenarios(goodScenarios + " ".repeat(20_000)) is AiParse.Invalid)

    @Test fun markdownFencedJsonAccepted() = assertTrue(AiResponseParser.scenarios("```json\n$goodScenarios\n```") is AiParse.Ok)

    @Test fun crisisResponseIsSurfacedNotTurnedIntoFiction() {
        assertEquals(AiOutcome.Crisis, run(service(FakeProvider(AiProviderResult.Text("""{"crisis":true}""")))))
    }

    @Test fun providerErrorsMapToOutcomes() {
        assertTrue(run(service(FakeProvider(AiProviderResult.NetworkError("offline")))) is AiOutcome.Failed)
        assertTrue(run(service(FakeProvider(AiProviderResult.ProviderError("boom")))) is AiOutcome.Failed)
        assertEquals(AiOutcome.RateLimited(30), run(service(FakeProvider(AiProviderResult.RateLimited(30)))))
    }

    @Test fun timeoutIsHandled() {
        val r = run(service(FakeProvider(AiProviderResult.Text(goodScenarios), delayMs = 5_000), timeout = 50))
        assertEquals(AiOutcome.Failed("The request timed out."), r)
    }

    @Test fun localRateLimiterBlocksBursts() {
        var t = 0L
        val s = service(FakeProvider(AiProviderResult.Text(goodScenarios)), RateLimiter(2, 10_000) { t })
        assertTrue(run(s) is AiOutcome.Success); assertTrue(run(s) is AiOutcome.Success)
        assertTrue(run(s) is AiOutcome.RateLimited)
        t += 10_000
        assertTrue(run(s) is AiOutcome.Success)
    }

    @Test fun letterAndSummaryParsers() {
        assertTrue(AiResponseParser.letter("""{"letter":"Hey past me, I hope you kept going and stayed kind."}""") is AiParse.Ok)
        assertTrue(AiResponseParser.letter("""{"letter":"hi"}""") is AiParse.Invalid)
        assertTrue(AiResponseParser.summary("""{"summary":"Your priorities moved toward health and family over time.","lessons":["rest"]}""") is AiParse.Ok)
        assertTrue(AiResponseParser.summary("nope") is AiParse.Invalid)
    }

    @Test fun shareFiltersPrivateFields() {
        val c = LetterContent("body", Mood.CALM, 30, "student", "goals", "worries", "exc", "hc", "hs")
        val s = AiShare(goals = true).apply(c)
        assertEquals("", s.body); assertEquals("goals", s.goals); assertEquals("", s.worries); assertNull(s.mood); assertNull(s.age)
        val prompt = PromptTemplates.scenarios(s).prompt
        assertFalse(prompt.contains("body")); assertTrue(prompt.contains("goals"))
    }

    @Test fun promptsCarrySafetyGuardAndTone() {
        val p = PromptTemplates.futureLetter(LetterContent("x"), Tone.FUNNY)
        assertTrue(p.prompt.contains("never a forecast")); assertTrue(p.prompt.contains("funny")); assertEquals(PromptTemplates.LETTER_V1, p.promptVersion)
    }

    @Test fun attachmentPolicy() {
        assertNull(AttachmentPolicy.validate(AttachmentType.PHOTO, "image/png", 100, 0))
        assertNotNull(AttachmentPolicy.validate(AttachmentType.PHOTO, "video/mp4", 100, 0))
        assertNotNull(AttachmentPolicy.validate(AttachmentType.PHOTO, "image/png", 100, AttachmentPolicy.MAX_PER_CAPSULE))
        assertNotNull(AttachmentPolicy.validate(AttachmentType.VIDEO, "video/mp4", 151L * 1024 * 1024, 0))
        assertEquals(AttachmentType.AUDIO, AttachmentPolicy.typeFor("audio/mp4")); assertEquals(AttachmentType.DOCUMENT, AttachmentPolicy.typeFor("application/pdf"))
    }
}
