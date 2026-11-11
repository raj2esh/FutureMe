package app.futureme.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.futureme.MainActivity
import app.futureme.R
import app.futureme.domain.Notifier

/** Notifications never contain letter text or titles: only that something is waiting. */
class AndroidNotifier(private val context: Context) : Notifier {
    init {
        val ch = NotificationChannel(CHANNEL, "Capsule delivery", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Tells you when a letter from your past is ready to open."
            lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    override fun canNotify(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val ch = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)
        return ch == null || ch.importance != NotificationManager.IMPORTANCE_NONE
    }

    @android.annotation.SuppressLint("MissingPermission") // guarded by canNotify() just below
    override fun notifyReady(capsuleId: String) {
        if (!canNotify()) throw SecurityException("notifications not allowed") // reconciler releases the claim and retries later
        val open = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_CAPSULE_ID, capsuleId)
        }
        val pi = PendingIntent.getActivity(context, capsuleId.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val publicVersion = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_capsule).setContentTitle("Future Me").setContentText("Something is waiting for you.").build()
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_capsule)
            .setContentTitle("Your future self is waiting")
            .setContentText("A message from your past is ready to open.")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(publicVersion)
            .setContentIntent(pi).setAutoCancel(true).setGroup(GROUP)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .build()
        // Same tag+id for a capsule: re-posting replaces instead of stacking.
        NotificationManagerCompat.from(context).notify("capsule", capsuleId.hashCode(), n)
    }

    companion object {
        const val CHANNEL = "capsule_delivery"
        const val GROUP = "futureme_capsules"
    }
}
