package app.futureme.data

import androidx.test.core.app.ApplicationProvider
import app.futureme.core.crypto.CryptoFailure
import app.futureme.core.crypto.DataKey
import app.futureme.core.time.DeliveryPlanner
import app.futureme.core.time.PlanValidation
import app.futureme.data.repo.*
import app.futureme.domain.*
import app.futureme.testutil.TestEnv
import app.futureme.testutil.firstOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class CapsuleRepositoryTest {
    private lateinit var env: TestEnv
    private val zone = ZoneId.of("Asia/Kolkata")

    @Before fun setUp() { env = TestEnv(ApplicationProvider.getApplicationContext()) }
    @After fun tearDown() = env.close()

    private fun planIn(days: Long) = DeliveryPlanner.resolve(LocalDate.ofInstant(env.clock.instant(), zone).plusDays(days), LocalTime.of(9, 0), zone)
    private fun draft(body: String = "Dear me, SECRET-BODY") = runBlocking {
        val id = env.capsules.createDraft()
        assertEquals(SaveOutcome.Saved, env.capsules.saveEdit(id, DraftEdit("My SECRET-TITLE", LetterContent(body, Mood.HOPEFUL, goals = "learn piano"))))
        id
    }

    @Test fun draftRoundTripAndEncryptedAtRest() = runBlocking {
        val id = draft()
        val d = env.capsules.get(id)!!
        assertEquals("My SECRET-TITLE", d.summary.title)
        assertEquals("Dear me, SECRET-BODY", d.content!!.body)
        assertEquals(Mood.HOPEFUL, d.summary.mood)
        val raw = env.db.capsules().get(id)!!
        val dump = String(raw.contentEnc, Charsets.ISO_8859_1) + String(raw.titleEnc, Charsets.ISO_8859_1)
        assertFalse(dump.contains("SECRET")); assertFalse(dump.contains("piano"))
        assertEquals(CapsuleStatus.DRAFT, d.summary.status)
    }

    @Test fun validationRejectsOversize() = runBlocking {
        val id = env.capsules.createDraft()
        assertTrue(env.capsules.saveEdit(id, DraftEdit("x".repeat(121), LetterContent())) is SaveOutcome.Invalid)
        assertTrue(env.capsules.saveEdit(id, DraftEdit("", LetterContent(body = "x".repeat(LetterContent.MAX_BODY + 1)))) is SaveOutcome.Invalid)
        assertEquals(SaveOutcome.NotFound, env.capsules.saveEdit("nope", DraftEdit("", LetterContent())))
    }

    @Test fun unreadableDraftIsNeverOverwritten() = runBlocking {
        val id = draft()
        val before = env.db.capsules().get(id)!!
        env.ring.forget(env.ring.ids().first())
        val d = env.capsules.get(id)!!
        assertTrue(d.summary.readability is Readability.Unreadable)
        assertNull(d.content)
        val out = env.capsules.saveEdit(id, DraftEdit("new", LetterContent("new text")))
        assertTrue(out is SaveOutcome.Unreadable)
        val after = env.db.capsules().get(id)!!
        assertArrayEquals(before.contentEnc, after.contentEnc); assertArrayEquals(before.titleEnc, after.titleEnc)
    }

    @Test fun wrongKeyIsReportedAsWrongKey() = runBlocking {
        val id = draft()
        val kid = env.ring.ids().first()
        env.ring.put(DataKey(kid, ByteArray(32) { 1 }))
        assertEquals(CryptoFailure.WRONG_KEY, (env.capsules.get(id)!!.summary.readability as Readability.Unreadable).reason)
    }

    @Test fun sealStoresFixedInstantAndZone() = runBlocking {
        val id = draft()
        val plan = planIn(30)
        val r = env.capsules.seal(id, plan, allowEditing = false)
        assertTrue(r is SealOutcome.Sealed)
        val row = env.db.capsules().get(id)!!
        assertEquals("SEALED", row.status)
        assertEquals(plan.deliveryAtUtc.toEpochMilli(), row.deliveryAtUtc)
        assertEquals("Asia/Kolkata", row.originalTimezone)
        assertEquals(plan.effectiveLocal.toString(), row.originalLocalDatetime)
        assertEquals(env.clock.instant().toEpochMilli(), row.sealedAt)
    }

    @Test fun sealRejectsPastAndBoundaryDates() = runBlocking {
        val id = draft()
        val now = env.clock.instant()
        for (at in listOf(now.minusSeconds(60), now)) {
            val plan = DeliveryPlanner.resolve(LocalDate.ofInstant(at, ZoneId.of("UTC")), LocalTime.ofInstant(at, ZoneId.of("UTC")), ZoneId.of("UTC"))
            val r = env.capsules.seal(id, plan, false)
            assertEquals(SealOutcome.BadDate(PlanValidation.NotInFuture), r)
        }
        assertEquals(CapsuleStatus.DRAFT, env.capsules.get(id)!!.summary.status) // draft preserved
        assertEquals("Dear me, SECRET-BODY", env.capsules.get(id)!!.content!!.body)
    }

    @Test fun sealRejectsEmptyLetterAndKeepsDraft() = runBlocking {
        val id = env.capsules.createDraft()
        assertEquals(SealOutcome.EmptyLetter, env.capsules.seal(id, planIn(5), false))
        assertEquals(CapsuleStatus.DRAFT, env.capsules.get(id)!!.summary.status)
    }

    @Test fun sealTwiceIsRejected() = runBlocking {
        val id = draft(); env.capsules.seal(id, planIn(5), false)
        assertEquals(SealOutcome.NotADraft, env.capsules.seal(id, planIn(6), false))
    }

    @Test fun sealUnreadableDraftIsRefused() = runBlocking {
        val id = draft(); env.ring.forget(env.ring.ids().first())
        assertTrue(env.capsules.seal(id, planIn(5), false) is SealOutcome.Unreadable)
        assertEquals(CapsuleStatus.DRAFT, env.capsules.get(id)!!.summary.status)
    }

    @Test fun sealedCapsuleLockedUnlessEditingAllowed() = runBlocking {
        val locked = draft(); env.capsules.seal(locked, planIn(5), allowEditing = false)
        assertEquals(SaveOutcome.NotEditable, env.capsules.saveEdit(locked, DraftEdit("t", LetterContent("changed"))))
        val editable = draft(); env.capsules.seal(editable, planIn(5), allowEditing = true)
        assertEquals(SaveOutcome.Saved, env.capsules.saveEdit(editable, DraftEdit("t", LetterContent("changed"))))
        assertEquals("changed", env.capsules.get(editable)!!.content!!.body)
    }

    @Test fun cannotOpenBeforeDeliveryThenCanAfter() = runBlocking {
        val id = draft(); val plan = planIn(3); env.capsules.seal(id, plan, false)
        assertTrue(env.capsules.open(id) is OpenOutcome.NotYet)
        env.clock.now = plan.deliveryAtUtc.minusMillis(1)
        assertTrue(env.capsules.open(id) is OpenOutcome.NotYet)
        env.clock.now = plan.deliveryAtUtc // exact boundary
        val r = env.capsules.open(id) as OpenOutcome.Opened
        assertEquals(CapsuleStatus.OPENED, r.detail.summary.status)
        assertEquals(plan.deliveryAtUtc, r.detail.summary.deliveryAtUtc)
        assertNotNull(r.detail.summary.openedAt)
        assertEquals("Dear me, SECRET-BODY", r.detail.content!!.body)
        assertTrue(env.capsules.open(id) is OpenOutcome.Opened) // idempotent
    }

    @Test fun openUnreadableDoesNotChangeState() = runBlocking {
        val id = draft(); val plan = planIn(1); env.capsules.seal(id, plan, false)
        env.clock.now = plan.deliveryAtUtc.plusSeconds(5)
        env.ring.forget(env.ring.ids().first())
        assertTrue(env.capsules.open(id) is OpenOutcome.Unreadable)
        assertEquals("SEALED", env.db.capsules().get(id)!!.status)
    }

    @Test fun openingDoesNotDependOnTheBackgroundJob() = runBlocking {
        val id = draft(); val plan = planIn(1); env.capsules.seal(id, plan, false)
        env.clock.now = plan.deliveryAtUtc.plusSeconds(1) // no reconcile ran
        assertEquals(CapsuleStatus.READY_TO_OPEN, env.capsules.get(id)!!.summary.effectiveStatus(env.clock.instant()))
        assertTrue(env.capsules.open(id) is OpenOutcome.Opened)
    }

    @Test fun markDueReadyAndNotificationClaimIsExactlyOnce() = runBlocking {
        val a = draft(); val b = draft()
        val pa = planIn(1); val pb = planIn(10)
        env.capsules.seal(a, pa, false); env.capsules.seal(b, pb, false)
        assertTrue(env.capsules.markDueReady(env.clock.instant()).isEmpty())
        env.clock.now = pa.deliveryAtUtc
        assertEquals(listOf(a), env.capsules.markDueReady(env.clock.instant()))
        assertTrue(env.capsules.markDueReady(env.clock.instant()).isEmpty()) // idempotent
        assertEquals(listOf(a), env.capsules.unnotifiedReady())
        assertTrue(env.capsules.claimNotification(a, env.clock.instant()))
        assertFalse(env.capsules.claimNotification(a, env.clock.instant()))
        assertTrue(env.capsules.unnotifiedReady().isEmpty())
        env.capsules.releaseNotification(a)
        assertEquals(listOf(a), env.capsules.unnotifiedReady())
    }

    @Test fun deleteCascadesEverything() = runBlocking {
        val id = draft()
        val add = env.attachments.add(id, AttachmentType.DOCUMENT, "a.txt", "text/plain", 5) { "hello".byteInputStream() }
        assertTrue(add is AttachOutcome.Added)
        env.reflections.save(id, ReflectionAnswers(whatChanged = "x"))
        env.capsules.delete(id)
        assertNull(env.capsules.get(id))
        assertTrue(env.db.attachments().all().isEmpty()); assertTrue(env.db.reflections().all().isEmpty())
        assertEquals(0, env.vault.dir.listFiles()!!.size)
    }

    @Test fun summariesIncludeAttachmentCounts() = runBlocking {
        val id = draft()
        env.attachments.add(id, AttachmentType.DOCUMENT, "a.txt", "text/plain", 5) { "hello".byteInputStream() }
        val s = env.capsules.observeSummaries().let { f -> firstOf(f) }
        assertEquals(1, s.single().attachmentCount)
    }

    @Test fun thoughtsAreOnePerDay() = runBlocking {
        assertTrue(env.thoughts.saveToday("first"))
        assertTrue(env.thoughts.saveToday("second"))
        assertFalse(env.thoughts.saveToday("   "))
        assertFalse(env.thoughts.saveToday("x".repeat(300)))
        val all = firstOf(env.thoughts.observeAll())
        assertEquals(listOf("second"), all.map { it.text })
        env.clock.advance(Duration.ofDays(1)); env.thoughts.saveToday("third")
        assertEquals(listOf("second", "third"), firstOf(env.thoughts.observeAll()).map { it.text })
    }

    @Test fun reflectionsSaveWithSkippedQuestions() = runBlocking {
        val id = draft()
        val rid = env.reflections.save(id, ReflectionAnswers(whatAchieved = "finished the course"))
        val r = firstOf(env.reflections.observeAll()).single()
        assertEquals(rid, r.id); assertEquals("", r.answers.whatChanged); assertEquals("finished the course", r.answers.whatAchieved)
        env.reflections.save(id, ReflectionAnswers(whatChanged = "edited"), existingId = rid)
        assertEquals(1, firstOf(env.reflections.observeAll()).size)
    }

    @Test fun timelineOrdersEvents() = runBlocking {
        val id = draft(); val plan = planIn(2); env.capsules.seal(id, plan, false)
        env.clock.now = plan.deliveryAtUtc.plusSeconds(60); env.capsules.open(id)
        env.reflections.save(id, ReflectionAnswers(whatChanged = "x"))
        val tl = Timeline.build(firstOf(env.capsules.observeSummaries()), firstOf(env.reflections.observeAll()), env.clock.instant())
        assertEquals(listOf(TimelineKind.REFLECTED, TimelineKind.OPENED, TimelineKind.DELIVERED, TimelineKind.SEALED, TimelineKind.CREATED).sorted(), tl.map { it.kind }.sorted())
        assertEquals(tl, tl.sortedByDescending { it.at })
    }
}
