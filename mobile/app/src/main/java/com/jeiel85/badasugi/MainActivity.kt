package com.jeiel85.badasugi

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.flow.MutableStateFlow
import com.jeiel85.badasugi.link.PairPayload
import com.jeiel85.badasugi.push.PushRegistrar
import com.jeiel85.badasugi.push.PushState
import com.jeiel85.badasugi.ui.AppRoot
import com.jeiel85.badasugi.ui.theme.BadasugiTheme

class MainActivity : ComponentActivity() {
    /** 알림에서 눌러 들어온 녹음 */
    private val openRecording = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        setContent {
            BadasugiTheme {
                AppRoot(container, openRecording)
            }
        }
    }

    override fun onStart() {
        super.onStart()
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
    }
}
