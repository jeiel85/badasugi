package com.jeiel85.badasugi.push

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.work.Notifications

/**
 * PC 에서 온 알림을 휴대폰 알림으로 보인다.
 *
 * - PC 가 녹음을 시작하면 '녹음 중' 상시 알림(경과 시간)을 띄우고, 끝나면 같은 자리를 '끝났어요'로 바꾼다.
 *   Android 16 이면 Live Update 로 올려 상태 표시줄 칩 · Now Bar 에 보이게 한다 ([Notifications.promote]).
 * - 회의 감지 · 받아 적기 결과 · 시험 알림은 보통 알림.
 */
object PcAlerts {
    const val CH_PC = "pc"
    const val CH_PC_REC = "pc-rec"

    /** 끝났다는 알림이 오지 않아도(PC 가 꺼짐) '녹음 중'이 끝없이 남지 않게 */
    private const val REC_TIMEOUT_MS = 8 * 3600_000L

    fun channels(): List<NotificationChannel> = listOf(
        NotificationChannel(CH_PC_REC, "PC 녹음", NotificationManager.IMPORTANCE_LOW).apply {
            description = "연결한 PC 가 녹음하는 동안 보이는 알림이에요"
            setShowBadge(false)
        },
        NotificationChannel(CH_PC, "PC 알림", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "회의 감지 · PC 에서 받아 적은 결과를 알려 줘요"
        },
    )

    fun show(context: Context, n: PcNotice, pcLabel: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 33 && !nm.areNotificationsEnabled()) return
        val tag = n.pcId
        // 녹음 시작 · 끝은 따로따로 보내져 늦게 닿을 수 있다 — 이미 보인 것보다 오래된 것은 버린다
        // (늦게 닿은 '시작'이 끝난 녹음을 '녹음 중'으로 되살리지 않게)
        if ((n.kind == PcNotice.REC_STARTED || n.kind == PcNotice.REC_STOPPED) && !takeRecEvent(context, n)) return
        when (n.kind) {
            PcNotice.REC_STARTED -> {
                nm.notify(tag, ID_REC, recording(context, n, pcLabel))
                val app = context.applicationContext
                Handler(Looper.getMainLooper()).postDelayed(
                    { Notifications.logPromotion(app, "PC 녹음 알림", ID_REC, tag) }, Notifications.PROMOTION_SETTLE_MS,
                )
            }
            PcNotice.REC_STOPPED -> nm.notify(tag, ID_REC, plain(context, CH_PC_REC, n.title, listOf(n.body, pcLabel)).setTimeoutAfter(3600_000L).build())
            PcNotice.MEETING -> nm.notify(tag, ID_MEETING, plain(context, CH_PC, n.title, listOf(n.body)).setTimeoutAfter(5 * 60_000L).build())
            // 받아 적기 결과 · 시험 · 모르는 종류 — 알림마다 따로 (여러 녹음이 겹쳐도 하나가 다른 것을 덮지 않게)
            else -> nm.notify(tag, n.id.hashCode(), plain(context, CH_PC, n.title, listOf(n.body, pcLabel)).build())
        }
    }

    /** 이 PC 의 녹음 알림으로 보일지 — 마지막으로 보인 것보다 오래되지 않았으면 그 순번과 때를 적고 true */
    @Synchronized
    private fun takeRecEvent(context: Context, n: PcNotice): Boolean {
        val prefs = context.getSharedPreferences("pc-alerts", Context.MODE_PRIVATE)
        val seqKey = "seq:${n.pcId}"
        if (n.isOlderThan(prefs.getLong(seqKey, 0L), prefs.getLong(n.pcId, 0L))) return false
        prefs.edit().apply {
            if (n.seq > 0) putLong(seqKey, n.seq)
            // 순번으로 새것임을 알았으면 때가 뒤로 갔어도 적는다 — PC 시계를 바로잡은 것
            if (n.ts > 0) putLong(n.pcId, n.ts)
        }.apply()
        return true
    }

    private fun recording(context: Context, n: PcNotice, pcLabel: String): Notification {
        val started = n.ts.takeIf { it > 0 && it <= System.currentTimeMillis() } ?: System.currentTimeMillis()
        val b = Notification.Builder(context, CH_PC_REC)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(n.title)
            .setContentText(pcLabel)
            .setUsesChronometer(true)
            .setWhen(started)
            .setShowWhen(true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setTimeoutAfter(REC_TIMEOUT_MS)
            .setContentIntent(Notifications.openApp(context))
        Notifications.promote(context, b)
        return b.build()
    }

    private fun plain(context: Context, channel: String, title: String, lines: List<String>): Notification.Builder {
        val text = lines.filter { it.isNotBlank() }.joinToString(" · ")
        return Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(Notifications.openApp(context))
    }

    private const val ID_REC = 2001
    private const val ID_MEETING = 2002
}
