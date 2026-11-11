package app.futureme.data.work

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.futureme.FutureMeApp
import app.futureme.MainActivity
import app.futureme.R
import app.futureme.core.time.Countdown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant

/** Privacy-conscious: shows only a countdown, never a title or any letter text. */
object NextCapsuleWidgetUpdater {
    fun text(next: Instant?, now: Instant): Pair<String, String> {
        if (next == null) return "Future Me" to "No sealed capsules yet"
        val r = Countdown.remaining(now, next)
        return "Next capsule" to when {
            r.isDue -> "Ready to open"
            r.days >= 1 -> "Opens in ${r.days} day" + if (r.days == 1L) "" else "s"
            else -> "Opens in ${r.hours}h ${r.minutes}m"
        }
    }

    suspend fun update(context: Context) {
        val container = (context.applicationContext as FutureMeApp).container
        val next = runCatching { container.db.capsules().sealedDeliveries().minOfOrNull { it.deliveryAtUtc } }.getOrNull()
        val ready = runCatching { container.db.capsules().unnotifiedReadyIds().isNotEmpty() }.getOrDefault(false)
        val (title, line) = if (ready) "Future Me" to "A letter is ready" else text(next?.let(Instant::ofEpochMilli), container.clock.instant())
        val mgr = AppWidgetManager.getInstance(context)
        val ids = mgr.getAppWidgetIds(ComponentName(context, NextCapsuleWidget::class.java))
        if (ids.isEmpty()) return
        val pi = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        for (id in ids) {
            val v = RemoteViews(context.packageName, R.layout.widget_next)
            v.setTextViewText(R.id.widget_title, title); v.setTextViewText(R.id.widget_line, line)
            v.setOnClickPendingIntent(R.id.widget_root, pi)
            mgr.updateAppWidget(id, v)
        }
    }
}

class NextCapsuleWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch { try { NextCapsuleWidgetUpdater.update(context) } finally { pending.finish() } }
    }
}
