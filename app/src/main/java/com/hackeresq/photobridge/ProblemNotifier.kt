package com.hackeresq.photobridge

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/** Tells the user about photos that did not arrive, since the phone is usually in a pocket. */
class ProblemNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val failed = LinkedHashSet<String>()

    init {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, context.getString(R.string.channel_problems), NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    @Synchronized
    fun photoFailed(name: String) {
        failed += name
        showFailed()
    }

    /** The camera often sends a photo again by itself, which settles the earlier failure. */
    @Synchronized
    fun photoArrived(name: String) {
        if (failed.remove(name)) showFailed()
    }

    @Synchronized
    fun clear() {
        failed.clear()
        manager.cancel(NOTIFICATION_ID)
    }

    @SuppressLint("MissingPermission") // Without the permission Android just does not show it.
    fun show(text: String) {
        val open = PendingIntent.getActivity(
            context, 2, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_bridge)
                .setContentTitle(context.getString(R.string.problem_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build(),
        )
    }

    private fun showFailed() {
        if (failed.isEmpty()) {
            manager.cancel(NOTIFICATION_ID)
        } else {
            show(context.getString(R.string.problem_photos, failed.joinToString()))
        }
    }

    private companion object {
        const val CHANNEL_ID = "problems"
        const val NOTIFICATION_ID = 2
    }
}
