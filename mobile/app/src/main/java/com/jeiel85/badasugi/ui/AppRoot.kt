package com.jeiel85.badasugi.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.record.RecorderState
import com.jeiel85.badasugi.ui.detail.DetailScreen
import com.jeiel85.badasugi.ui.home.HomeScreen
import com.jeiel85.badasugi.ui.pc.PcSessionScreen
import com.jeiel85.badasugi.ui.record.RecordingScreen
import com.jeiel85.badasugi.ui.settings.SettingsScreen
import com.jeiel85.badasugi.ui.theme.bd
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 화면 이동: 처음 화면(녹음 목록 + 녹음 버튼) 하나에, 위로 덮는 화면들 —
 * 설정(PC 연결 포함) · PC 의 기록 · 녹음 상세 · 녹음 중 화면. 내비게이션 라이브러리 없이 충분하다
 */
@Composable
fun AppRoot(c: AppContainer, openRecording: MutableStateFlow<String?>) {
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var pcSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var pcSessionPc by rememberSaveable { mutableStateOf<String?>(null) }
    /** 녹음 중 화면을 접어 두었는지 (새 녹음마다 다시 편다) */
    var collapsedFor by rememberSaveable { mutableStateOf<String?>(null) }

    val rec by c.recorder.state.collectAsState()
    val recording = rec as? RecorderState.Recording

    val pendingPair by c.pendingPair.collectAsState()
    LaunchedEffect(pendingPair) {
        if (pendingPair != null) {
            detailId = null
            pcSessionId = null
            settingsOpen = true
            recording?.let { collapsedFor = it.id }
        }
    }
    val open by openRecording.collectAsState()
    LaunchedEffect(open) {
        open?.let {
            settingsOpen = false
            pcSessionId = null
            detailId = it
            openRecording.value = null
        }
    }

    BackHandler(enabled = detailId != null || pcSessionId != null || settingsOpen) {
        when {
            detailId != null -> detailId = null
            pcSessionId != null -> pcSessionId = null
            else -> settingsOpen = false
        }
    }

    Surface(Modifier.fillMaxSize(), color = bd.bg) {
        Box(Modifier.fillMaxSize()) {
            HomeScreen(
                c,
                onOpen = { detailId = it },
                onOpenPcRecord = { pc, sid -> pcSessionPc = pc; pcSessionId = sid },
                onSettings = { settingsOpen = true },
                onExpandRecording = { collapsedFor = null },
            )
            if (settingsOpen) SettingsScreen(c, onBack = { settingsOpen = false })
            pcSessionId?.let { id -> pcSessionPc?.let { pc -> PcSessionScreen(c, pc, id, onBack = { pcSessionId = null }) } }
            detailId?.let { id -> DetailScreen(c, id, onBack = { detailId = null }) }
            recording?.takeIf { it.id != collapsedFor }?.let { r ->
                RecordingScreen(c, r, onCollapse = { collapsedFor = r.id })
            }
        }
    }
}
