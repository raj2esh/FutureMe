package app.futureme.data.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.*
import app.futureme.FutureMeApp
import app.futureme.domain.DeliveryScheduler
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit

object DeliveryTiming {
    /** One-shot work is armed only this far ahead; the periodic reconcile arms the rest as they come within range. */
    val HORIZON: Duration = Duration.ofDays(400)
    fun delayMillis(deliveryAt: Instant, now: Instant): Long = maxOf(0L, Duration.between(now, deliveryAt).toMillis())
    fun withinHorizon(deliveryAt: Instant, now: Instant) = Duration.between(now, deliveryAt) <= HORIZON
}

/**
 * WorkManager gives eventual (not exact-to-the-second) execution. Each sealed capsule has one unique
 * one-shot job (replacing, so never duplicated) plus a shared periodic reconcile that also recovers anything
 * the one-shot jobs missed.
 */
class WorkDeliveryScheduler(private val context: Context) : DeliveryScheduler {
    private val wm get() = WorkManager.getInstance(context)

    override fun schedule(capsuleId: String, deliveryAtUtc: Instant, now: Instant) {
        if (!DeliveryTiming.withinHorizon(deliveryAtUtc, now)) return // armed later by the periodic reconcile
        val req = OneTimeWorkRequestBuilder<DeliveryWorker>()
            .setInitialDelay(DeliveryTiming.delayMillis(deliveryAtUtc, now), TimeUnit.MILLISECONDS)
            .addTag(TAG_ALL)
            .build()
        wm.enqueueUniqueWork(uniqueName(capsuleId), ExistingWorkPolicy.REPLACE, req)
    }

    override fun cancel(capsuleId: String) { wm.cancelUniqueWork(uniqueName(capsuleId)) }

    override fun ensurePeriodicReconcile() {
        val req = PeriodicWorkRequestBuilder<DeliveryWorker>(12, TimeUnit.HOURS)
            .setInputData(workDataOf(KEY_FULL to true)).addTag(TAG_ALL).build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    override fun cancelAll() { wm.cancelAllWorkByTag(TAG_ALL) }

    /** Immediate reconcile + re-arm (after boot, update, clock/zone change). Collapses repeated triggers. */
    fun enqueueFullReconcile() {
        val req = OneTimeWorkRequestBuilder<DeliveryWorker>().setInputData(workDataOf(KEY_FULL to true)).addTag(TAG_ALL).build()
        wm.enqueueUniqueWork(SYSTEM_EVENT, ExistingWorkPolicy.REPLACE, req)
    }

    companion object {
        const val TAG_ALL = "futureme-delivery"
        const val PERIODIC = "futureme-periodic-reconcile"
        const val SYSTEM_EVENT = "futureme-system-event"
        const val KEY_FULL = "full"
        fun uniqueName(id: String) = "deliver-$id"
    }
}

class DeliveryWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as FutureMeApp).container
        return try {
            container.reconciler.reconcile()
            if (inputData.getBoolean(WorkDeliveryScheduler.KEY_FULL, false)) container.reconciler.rescheduleAll(container.scheduler)
            NextCapsuleWidgetUpdater.update(applicationContext)
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}

/** Boot, app update, clock change and timezone change all just trigger one full reconcile. */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED ->
                (context.applicationContext as FutureMeApp).container.workScheduler.enqueueFullReconcile()
        }
    }
}
