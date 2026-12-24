package com.hackeresq.photobridge

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow

/** The camera's battery, as it last said over Bluetooth or Wi-Fi. */
object CameraBattery {
    /** How full it is, or null if the camera did not say. */
    val percent = MutableStateFlow<Int?>(null)

    private const val LOW = 15
    private const val CHARGED = 25
    private const val CHANNEL_ID = "camera-battery"
    private const val NOTIFICATION_ID = 6

    /** Warns once when the battery gets low, and not again until it has been charged or swapped. */
    fun report(context: Context, level: Int?) {
        percent.value = level
        if (level == null) return
        // Kept on the phone, as opening the app again is no reason to repeat the warning.
        val prefs = context.getSharedPreferences("camera-battery", Context.MODE_PRIVATE)
        val warned = prefs.getBoolean("warned", false)
        if (level <= LOW && !warned) {
            prefs.edit { putBoolean("warned", true) }
            warn(context, level)
        } else if (level >= CHARGED && warned) {
            prefs.edit { putBoolean("warned", false) }
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }
    }

    @SuppressLint("MissingPermission") // Without the permission Android just does not show it.
    private fun warn(context: Context, level: Int) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID, context.getString(R.string.channel_battery), NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
        val open = PendingIntent.getActivity(
            context, 6, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_bridge)
                .setContentTitle(context.getString(R.string.battery_low))
                .setContentText(context.getString(R.string.battery_low_text, level))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }
}
