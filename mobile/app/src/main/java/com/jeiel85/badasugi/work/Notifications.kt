package com.jeiel85.badasugi.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.ForegroundInfo
import com.jeiel85.badasugi.MainActivity
import com.jeiel85.badasugi.R

object Notifications {
    const val CH_RECORD = "record"
    const val CH_WORK = "work"
    const val CH_DONE = "done"

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CH_RECORD, "녹음 중", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "녹음하는 동안 보이는 알림이에요"
                    setShowBadge(false)
                },
                NotificationChannel(CH_WORK, "받아 적기 · 보내기", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "받아 적거나 PC 로 보내는 동안 보이는 알림이에요"
                    setShowBadge(false)
                },
                NotificationChannel(CH_DONE, "다 됐어요", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "받아 적기가 끝나면 알려 줘요"
                },
            ),
        )
    }

    fun openApp(context: Context, recordingId: String? = null): PendingIntent {
        val i = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { recordingId?.let { putExtra(MainActivity.EXTRA_RECORDING, it) } }
        return PendingIntent.getActivity(
            context, recordingId?.hashCode() ?: 0, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun progress(context: Context, title: String, text: String, pct: Int?): Notification =
        Notification.Builder(context, CH_WORK)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp(context))
            .apply { if (pct != null) setProgress(100, pct, false) else setProgress(0, 0, true) }
            .build()

    fun foreground(context: Context, id: Int, n: Notification): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(id, n)
        }

    fun done(context: Context, recordingId: String, title: String, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33 && !nm.areNotificationsEnabled()) return
        val n = Notification.Builder(context, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openApp(context, recordingId))
            .build()
        nm.notify(recordingId.hashCode(), n)
    }
}
