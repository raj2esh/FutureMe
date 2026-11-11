package app.futureme.domain

import java.time.Instant

interface DeliveryStore {
    /** Moves every SEALED capsule whose delivery instant has passed to READY_TO_OPEN. Returns their ids. */
    suspend fun markDueReady(now: Instant): List<String>
    suspend fun unnotifiedReady(): List<String>
    /** Atomically claims the notification; true for exactly one caller per capsule. */
    suspend fun claimNotification(id: String, now: Instant): Boolean
    suspend fun releaseNotification(id: String)
    suspend fun sealedDeliveries(): List<Pair<String, Instant>>
}

interface Notifier {
    fun canNotify(): Boolean
    fun notifyReady(capsuleId: String)
}

interface DeliveryScheduler {
    /** Idempotent: calling again for the same capsule replaces the earlier request (no duplicates). */
    fun schedule(capsuleId: String, deliveryAtUtc: Instant, now: Instant)
    fun cancel(capsuleId: String)
    fun ensurePeriodicReconcile()
    fun cancelAll()
}

data class ReconcileResult(val becameReady: Int, val notified: Int, val blockedByPermission: Boolean, val failed: Int)

/**
 * Brings stored state up to date with the clock and posts at most one notification per capsule.
 * Safe to call from a worker, on app start, after boot, and after time/zone changes.
 */
class DeliveryReconciler(
    private val store: DeliveryStore,
    private val notifier: Notifier,
    private val clock: java.time.Clock,
    private val notificationsEnabled: suspend () -> Boolean = { true },
) {
    suspend fun reconcile(): ReconcileResult {
        val now = clock.instant()
        val ready = store.markDueReady(now)
        if (!notificationsEnabled() || !notifier.canNotify()) return ReconcileResult(ready.size, 0, true, 0)
        var notified = 0; var failed = 0
        for (id in store.unnotifiedReady()) {
            if (!store.claimNotification(id, now)) continue
            try {
                notifier.notifyReady(id); notified++
            } catch (e: Exception) {
                store.releaseNotification(id); failed++
            }
        }
        return ReconcileResult(ready.size, notified, false, failed)
    }

    /** Re-arms the one-shot work for every sealed capsule (after boot/update/clock change). */
    suspend fun rescheduleAll(scheduler: DeliveryScheduler) {
        val now = clock.instant()
        scheduler.ensurePeriodicReconcile()
        store.sealedDeliveries().forEach { (id, at) -> scheduler.schedule(id, at, now) }
    }
}
