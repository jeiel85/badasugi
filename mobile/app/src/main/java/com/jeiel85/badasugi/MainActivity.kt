package com.jeiel85.badasugi

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color as AColor
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toArgb
import com.jeiel85.badasugi.ui.theme.DarkBd
import com.jeiel85.badasugi.ui.theme.LightBd
import kotlinx.coroutines.flow.MutableStateFlow
import com.jeiel85.badasugi.link.PairPayload
import com.jeiel85.badasugi.push.PushRegistrar
import com.jeiel85.badasugi.push.PushState
import com.jeiel85.badasugi.ui.AppRoot
import com.jeiel85.badasugi.ui.theme.BadasugiTheme
import com.jeiel85.badasugi.work.Notifications

class MainActivity : ComponentActivity() {
    /** 알림에서 눌러 들어온 녹음 */
    private val openRecording = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 첫 화면이 그려지기 전 창 배경도 고른 밝기로 (휴대폰 설정과 다르게 정했을 때 반대 색이 비치지 않게)
        val systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val startDark = container.settings.current.theme.dark(systemDark)
        window.setBackgroundDrawable(ColorDrawable((if (startDark) DarkBd else LightBd).bg.toArgb()))
        if (savedInstanceState == null) handle(intent)
        setContent {
            val settings by container.settings.flow.collectAsState()
            val dark = settings.theme.dark(isSystemInDarkTheme())
            // 상태 표시줄 · 내비게이션 막대 아이콘도 고른 밝기에 맞춘다 (기본값은 휴대폰 설정만 본다)
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(AColor.TRANSPARENT, AColor.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
                )
                window.setBackgroundDrawable(ColorDrawable((if (dark) DarkBd else LightBd).bg.toArgb()))
                onDispose {}
            }
            BadasugiTheme(dark = dark) {
                AppRoot(container, openRecording)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // 녹음 중에 개발자 옵션('모든 앱의 실시간 알림')을 바꾸고 돌아왔으면 녹음 알림도 바로 바뀌게
        container.recorder.nowBarRoute.value = Notifications.currentRoute(this)
        // 앱을 켤 때 닿지 않던 PC 도, 앞으로 돌아올 때마다 알림 구독을 다시 맡겨 본다 (이미 받아 준 PC 는 건너뛴다)
        if (PushState(this).enabled) PushRegistrar.ensureAllAsync(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(EXTRA_RECORDING)?.let { openRecording.value = it }
        if (intent.action == Intent.ACTION_VIEW) {
            val link = intent.dataString ?: return
            PairPayload.fromLink(link)?.let { container.pendingPair.value = it }
        }
    }

    companion object {
        const val EXTRA_RECORDING = "recording"

        /** enableEdgeToEdge 기본값과 같은 내비게이션 막대 덧칠 (3버튼 내비게이션일 때만 보인다) */
        private val LIGHT_SCRIM = AColor.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val DARK_SCRIM = AColor.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}
