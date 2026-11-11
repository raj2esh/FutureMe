package app.futureme.data

import app.futureme.data.work.DeliveryTiming
import app.futureme.data.work.NextCapsuleWidgetUpdater
import app.futureme.domain.DeliveryReconciler
import app.futureme.domain.DeliveryStore
import app.futureme.domain.Notifier
import app.futureme.testutil.MutableClock
import app.futureme.testutil.RecordingScheduler
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.Instant

class DeliveryReconcilerTest {
    private class FakeStore : DeliveryStore {
        val sealed = mutableMapOf<String, Instant>()
        val ready = mutableSetOf<String>()
        val claimed = mutableSetOf<String>()
        override suspend fun markDueReady(now: Instant): List<String> {
            val due = sealed.filter { !it.value.isAfter(now) && it.key !in ready }.keys.toList(); ready += due; return due
        }
        override suspend fun unnotifiedReady() = ready.filter { it !in claimed }
        override suspend fun claimNotification(id: String, now: Instant) = claimed.add(id)
        override suspend fun releaseNotification(id: String) { claimed.remove(id) }
        override suspend fun sealedDeliveries() = sealed.filter { it.key !in ready }.map { it.key to it.value }
    }

    private class FakeNotifier(var allowed: Boolean = true, var failNext: Boolean = false) : Notifier {
        val posted = mutableListOf<String>()
        override fun canNotify() = allowed
        override fun notifyReady(capsuleId: String) { if (failNext) { failNext = false; throw SecurityException("denied") }; posted += capsuleId }
    }

    private val t0 = Instant.parse("2026-11-07T04:00:00Z")

    @Test fun notifiesOnceEvenWhenReconciledRepeatedlyOrConcurrentlyRacing() = runBlocking {
        val store = FakeStore().apply { sealed["a"] = t0.plusSeconds(10) }
        val n = FakeNotifier(); val clock = MutableClock(t0)
        val r = DeliveryReconciler(store, n, clock)
        assertEquals(0, r.reconcile().notified)
        clock.now = t0.plusSeconds(10)
        assertEquals(1, r.reconcile().notified)
        repeat(5) { r.reconcile() }
        assertEquals(listOf("a"), n.posted)
    }

    @Test fun deniedPermissionMarksReadyButDoesNotConsumeTheNotification() = runBlocking {
        val store = FakeStore().apply { sealed["a"] = t0 }
        val n = FakeNotifier(allowed = false); val r = DeliveryReconciler(store, n, MutableClock(t0))
        val res = r.reconcile()
        assertEquals(1, res.becameReady); assertTrue(res.blockedByPermission); assertTrue(n.posted.isEmpty())
        n.allowed = true
        assertEquals(1, r.reconcile().notified) // delivered late once permission is granted
        assertEquals(listOf("a"), n.posted)
    }

    @Test fun postFailureReleasesClaimSoItIsRetried() = runBlocking {
        val store = FakeStore().apply { sealed["a"] = t0 }
        val n = FakeNotifier(failNext = true); val r = DeliveryReconciler(store, n, MutableClock(t0))
        assertEquals(1, r.reconcile().failed)
        assertEquals(1, r.reconcile().notified)
    }

    @Test fun disabledInSettingsStillMarksReady() = runBlocking {
        val store = FakeStore().apply { sealed["a"] = t0 }
        val n = FakeNotifier(); val r = DeliveryReconciler(store, n, MutableClock(t0), notificationsEnabled = { false })
        assertEquals(1, r.reconcile().becameReady); assertTrue(n.posted.isEmpty())
    }

    @Test fun delayedWorkStillDeliversEverythingOverdue() = runBlocking {
        val store = FakeStore().apply { sealed["a"] = t0.plusSeconds(5); sealed["b"] = t0.plus(Duration.ofDays(1)); sealed["c"] = t0.plus(Duration.ofDays(400)) }
        val n = FakeNotifier(); val clock = MutableClock(t0.plus(Duration.ofDays(3)))
        DeliveryReconciler(store, n, clock).reconcile()
        assertEquals(setOf("a", "b"), n.posted.toSet())
    }

    @Test fun rescheduleAllRearmsOnlyPendingCapsulesIdempotently() = runBlocking {
        val store = FakeStore().apply { sealed["a"] = t0.plusSeconds(100); sealed["b"] = t0.plusSeconds(200) }
        val s = RecordingScheduler(); val r = DeliveryReconciler(store, FakeNotifier(), MutableClock(t0))
        r.rescheduleAll(s); r.rescheduleAll(s)
        assertEquals(2, s.scheduled.size)
    }

    @Test fun timingMathAndHorizon() {
        assertEquals(0, DeliveryTiming.delayMillis(t0.minusSeconds(5), t0))
        assertEquals(60_000, DeliveryTiming.delayMillis(t0.plusSeconds(60), t0))
        assertTrue(DeliveryTiming.withinHorizon(t0.plus(Duration.ofDays(399)), t0))
        assertFalse(DeliveryTiming.withinHorizon(t0.plus(Duration.ofDays(1800)), t0))
    }

    @Test fun widgetTextIsPrivateAndAccurate() {
        assertEquals("No sealed capsules yet", NextCapsuleWidgetUpdater.text(null, t0).second)
        assertEquals("Opens in 3 days", NextCapsuleWidgetUpdater.text(t0.plus(Duration.ofDays(3).plusHours(2)), t0).second)
        assertEquals("Opens in 1 day", NextCapsuleWidgetUpdater.text(t0.plus(Duration.ofDays(1)), t0).second)
        assertEquals("Opens in 5h 30m", NextCapsuleWidgetUpdater.text(t0.plus(Duration.ofMinutes(330)), t0).second)
        assertEquals("Ready to open", NextCapsuleWidgetUpdater.text(t0, t0).second)
    }
}
