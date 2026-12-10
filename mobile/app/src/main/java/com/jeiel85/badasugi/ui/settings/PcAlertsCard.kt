package com.jeiel85.badasugi.ui.settings

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.push.PushRegistrar
import com.jeiel85.badasugi.push.PushState
import com.jeiel85.badasugi.push.UnifiedPush
import com.jeiel85.badasugi.ui.BdCard
import com.jeiel85.badasugi.ui.Gap
import com.jeiel85.badasugi.ui.QuietButton
import com.jeiel85.badasugi.ui.SecondaryButton
import com.jeiel85.badasugi.ui.theme.bd
import com.jeiel85.badasugi.work.Notifications
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * 설정 › PC 알림 — PC 에서 오는 알림(ntfy 로 받음)과, 휴대폰 녹음을 PC 에 알리기.
 * Android 16 이면 실시간 알림(Live Update)이 꺼져 있을 때 켜는 곳으로 안내한다.
 */
@Composable
fun PcAlertsCard(c: AppContainer, tellPc: Boolean, onTellPc: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember { PushState(context) }
    val tick by PushState.changes.collectAsState()
    val links by c.pc.links.collectAsState()
    // 스토어에서 ntfy 를 설치하고 · 시스템 설정에서 돌아오면 다시 본다
    var resumed by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumed++
        onPauseOrDispose { }
    }
    val distributor = remember(tick, resumed) { UnifiedPush.pick(context) }
    val snap = remember(tick) { Snap(state.enabled, state.endpoint, state.lastError, state.registeredPcs) }
    val promotedOff = remember(resumed) { promotedNotificationsOff(context) }
    val viaGemini = remember(resumed) { Notifications.nowBarViaGemini(context) }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    // 한 번도 열지 않은 배포자 — 열어야 알림을 받는다 ([UnifiedPush.neverOpened])
    var openFirst by remember { mutableStateOf<String?>(null) }

    val enable = {
        val d = UnifiedPush.pick(context)
        if (d == null) {
            message = "알림을 전해 줄 ntfy 앱이 없어요 — 설치한 뒤 다시 켜 주세요"
        } else {
            state.enabled = true
            state.lastError = null
            message = null
            openFirst = d.takeIf { UnifiedPush.neverOpened(context, it) }
            UnifiedPush.register(context, d)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enable() else message = "알림 권한을 주어야 PC 알림을 보여 줄 수 있어요"
    }

    BdCard(Modifier.fillMaxWidth()) {
        Toggle(
            "PC 알림 받기",
            "PC 가 녹음을 시작하거나 마칠 때, 회의를 알아챘을 때, 보낸 녹음을 받아 적었을 때 알려 줘요. " +
                "ntfy 앱이 알림을 전해 주고, 내용은 이 휴대폰만 풀 수 있게 잠가서 보내요",
            snap.enabled,
        ) { on ->
            if (on) {
                if (Build.VERSION.SDK_INT >= 33 && !notificationsAllowed(context)) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else enable()
            } else {
                state.enabled = false
                message = null
                scope.launch {
                    PushRegistrar.unregisterAll(context)
                    UnifiedPush.unregister(context)
                }
            }
        }
        if (snap.enabled) {
            val registered = snap.registered.count { id -> links.any { it.pcId == id } }
            val status = when {
                snap.error != null -> snap.error
                snap.endpoint == null -> "ntfy 에서 알림 주소를 받는 중이에요"
                links.isEmpty() -> "연결한 PC 가 없어요 — PC 탭에서 연결하면 알림을 등록해요"
                else -> "PC ${links.size}대 중 ${registered}대에 등록했어요" +
                    if (registered < links.size) " — 꺼져 있는 PC 는 켜지면 등록해요 (PC 가 v0.8 이상이어야 해요)" else ""
            }
            Text(status, style = MaterialTheme.typography.bodySmall, color = if (snap.error != null) bd.rec else bd.muted)
            openFirst?.let { pkg ->
                Gap(4.dp)
                Text(
                    "${UnifiedPush.label(context, pkg)} 앱을 한 번 열어 주세요 — 막 설치한 채로는 알림을 기다리지 못해요",
                    style = MaterialTheme.typography.bodySmall, color = bd.accent,
                )
                QuietButton("${UnifiedPush.label(context, pkg)} 열기", {
                    if (UnifiedPush.open(context, pkg)) openFirst = null
                })
            }
            Gap(6.dp)
            Column {
                if (snap.error != null || snap.endpoint == null) {
                    QuietButton("다시 등록하기", { enable() })
                }
                if (registered > 0) {
                    SecondaryButton(if (testing) "보내는 중…" else "시험 알림 보내기", {
                        testing = true
                        scope.launch {
                            message = sendTest(c, state)
                            testing = false
                        }
                    }, enabled = !testing)
                }
            }
        }
        if (distributor == null) {
            Gap(4.dp)
            Text("PC 알림은 ntfy 앱(무료 · 계정 없이)이 전해 줘요.", style = MaterialTheme.typography.bodySmall, color = bd.muted)
            QuietButton("ntfy 설치하기", { if (!openStore(context)) message = CANT_OPEN })
        }
        if (promotedOff) {
            Gap(4.dp)
            Text(
                "실시간 알림이 꺼져 있어요 — 켜면 녹음하는 동안 상태 표시줄 · Now Bar 에 녹음 시간이 보여요",
                style = MaterialTheme.typography.bodySmall, color = bd.muted,
            )
            QuietButton("실시간 알림 켜기", { if (!openPromotedSettings(context)) message = CANT_OPEN })
        } else if (viaGemini) {
            Gap(4.dp)
            Text(
                "갤럭시 Now Bar 에는 녹음이 'Gemini Intelligence' 이름으로 보여요 — " +
                    "개발자 옵션에서 '모든 앱의 실시간 알림'을 켜면 받아쓰기 이름으로 보여요",
                style = MaterialTheme.typography.bodySmall, color = bd.muted,
            )
            QuietButton("개발자 옵션 열기", { if (!openDeveloperSettings(context)) message = CANT_OPEN })
        }
        message?.let {
            Gap(4.dp)
            Text(it, style = MaterialTheme.typography.bodySmall, color = bd.accent)
        }
        Divider()
        Toggle("휴대폰 녹음을 PC 에 알리기", "녹음을 시작하거나 마치면 연결한 PC 에 Windows 알림으로 보여요", tellPc, onTellPc)
    }
}

/** 화면에 보일 등록 상태 (prefs 를 읽은 것 — [PushState.changes] 가 바뀔 때마다 다시 읽는다) */
private data class Snap(val enabled: Boolean, val endpoint: String?, val error: String?, val registered: Set<String>)

/** 등록한 PC 마다 시험 알림 — 결과를 한 줄로 */
private suspend fun sendTest(c: AppContainer, state: PushState): String {
    val targets = c.pc.links.value.filter { it.pcId in state.registeredPcs }
    val failed = mutableListOf<String>()
    for (l in targets) {
        try {
            c.clientFor(l).testPush()
        } catch (e: IOException) {
            failed += "${l.label}: ${e.message}"
        }
    }
    return if (failed.isEmpty()) "PC 가 시험 알림을 보냈어요 — 곧 알림이 와요" else failed.joinToString("\n")
}

private fun notificationsAllowed(context: Context) =
    context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

private fun promotedNotificationsOff(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 36 && !context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()

/** 앞에서부터 열리는 화면 하나를 연다 — 제조사가 화면을 뺀 기기에서 앱이 죽지 않게, 다 없으면 false */
private fun startFirst(context: Context, vararg intents: Intent): Boolean {
    for (i in intents) {
        try {
            context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
    return false
}

private fun openPromotedSettings(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < 36) return false
    return startFirst(
        context,
        Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )
}

/** 개발자 옵션 — 꺼져 있어 화면이 없으면 휴대폰 정보(빌드 번호를 일곱 번 눌러 켜는 곳)로 */
private fun openDeveloperSettings(context: Context): Boolean = startFirst(
    context,
    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
    Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
    Intent(Settings.ACTION_SETTINGS),
)

/** Play 스토어(없으면 웹)의 ntfy */
private fun openStore(context: Context): Boolean {
    val pkg = UnifiedPush.NTFY_PACKAGE
    return startFirst(
        context,
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")),
        Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")),
    )
}

private const val CANT_OPEN = "그 화면을 열지 못했어요 — 휴대폰 설정에서 직접 찾아 주세요"
