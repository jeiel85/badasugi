package com.jeiel85.badasugi.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.work.ForegroundInfo
import com.jeiel85.badasugi.MainActivity
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.push.PcAlerts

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
            ) + PcAlerts.channels(),
        )
    }

    /**
     * 녹음 중 알림을 Android 16 의 Live Update 로 올려 달라고 한다 — 상태 표시줄 칩 · 잠금 화면 · Now Bar(갤럭시)에
     * 경과 시간이 보인다 (칩에는 `setUsesChronometer` 의 시간이 — 짧은 글(`setShortCriticalText`)을 넣으면 시간 대신 글이
     * 보이므로 넣지 않는다). 사용자가 설정에서 이 앱의 실시간 알림을 끄면 보통 알림으로 남는다.
     * 조건: 진행 중(ongoing) · 제목 있음 · 기본 스타일 · 색 입히지 않음(setColorized) · 채널 중요도가 최소가 아님
     *
     * 갤럭시는 일반 앱의 Live Update 를 개발자 옵션 '모든 앱의 실시간 알림'이 켜져 있을 때만 Now Bar 에 올린다.
     * 그 옵션이 꺼져 있으면 One UI 의 SystemUI 가 따로 보는 extra(`android.ongoingActivityNoti.automation`)를 달아
     * Now Bar · 상태 표시줄 칩으로 옮기게 한다 — 다만 이 자리는 Gemini 의 앱 자동화용이라 이름 · 아이콘이
     * "Gemini Intelligence" 로 바뀌어 보인다. 옵션이 켜져 있으면 이 extra 를 빼서 받아쓰기 이름 그대로 뜨게 한다.
     * 그 밖의 삼성 extra(`…style` 등)는 넣지 않는다 — One UI 8.5 에서 다른 경로로 빠져 오히려 안 뜬다.
     * One UI 8.0(Android 16 첫 판)은 앱이 무엇을 해도 승격하지 않는다(canPostPromotedNotifications 가 false) — 8.5 부터.
     */
    fun promote(context: Context, b: Notification.Builder) {
        // FLAG_PROMOTED_ONGOING 은 시스템이 승격한 결과로 붙이는 플래그라 앱이 직접 달 수 없다 — 요청은 이 extra 로
        // (Notification.EXTRA_REQUEST_PROMOTED_ONGOING · NotificationCompat.setRequestPromotedOngoing 과 같은 값.
        //  상수는 SDK 36.1 부터라 compileSdk 36 에서는 값으로 쓴다)
        if (Build.VERSION.SDK_INT < 36) return
        val viaGemini = nowBarViaGemini(context)
        b.addExtras(
            Bundle().apply {
                putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
                if (viaGemini) {
                    putBoolean(SAMSUNG_NOWBAR, true)
                    putString(SAMSUNG_NOWBAR_PACKAGE, context.packageName)
                }
            },
        )
    }

    /** 갤럭시 Now Bar 에 "Gemini Intelligence" 이름으로 올라가는 길을 쓰는지 — 개발자 옵션이 꺼진 Android 16 갤럭시 */
    fun nowBarViaGemini(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 36 &&
            Build.MANUFACTURER.equals("samsung", ignoreCase = true) &&
            !samsungNowBarAllApps(context)

    /** 개발자 옵션 '모든 앱의 실시간 알림' (One UI 의 Settings.Secure 값 — 문서화되지 않음) */
    private fun samsungNowBarAllApps(context: Context): Boolean = try {
        Settings.Secure.getString(context.contentResolver, SAMSUNG_NOWBAR_ALL_APPS) == "1"
    } catch (_: Exception) {
        false
    }

    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"

    // One UI 가 일반 앱의 Live Update 를 Now Bar 로 옮기게 하는 표시 (문서화되지 않은 값 — One UI 업데이트 때 다시 확인)
    private const val SAMSUNG_NOWBAR = "android.ongoingActivityNoti.automation"
    private const val SAMSUNG_NOWBAR_PACKAGE = "android.ongoingActivityNoti.automationPackage"
    private const val SAMSUNG_NOWBAR_ALL_APPS = "enable_notification_nowbar_test"

    /** 녹음 알림의 강조색 — 화면의 녹음 빨강(rec)과 같다. 알림 아이콘 · 단추 글자에만 입힌다(배경을 칠하면 승격이 안 된다) */
    const val REC_COLOR = 0xFFE5484D.toInt()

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
