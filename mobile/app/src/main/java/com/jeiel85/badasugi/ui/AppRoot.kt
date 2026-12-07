package com.jeiel85.badasugi.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jeiel85.badasugi.AppContainer
import com.jeiel85.badasugi.R
import com.jeiel85.badasugi.ui.detail.DetailScreen
import com.jeiel85.badasugi.ui.home.HomeScreen
import com.jeiel85.badasugi.ui.pc.PcScreen
import com.jeiel85.badasugi.ui.pc.PcSessionScreen
import com.jeiel85.badasugi.ui.settings.SettingsScreen
import com.jeiel85.badasugi.ui.theme.bd
import kotlinx.coroutines.flow.MutableStateFlow

enum class Tab(val label: String, @DrawableRes val icon: Int) {
    RECORD("녹음", R.drawable.ic_mic),
    PC("PC", R.drawable.ic_monitor),
    SETTINGS("설정", R.drawable.ic_sliders),
}

/** 화면 이동: 아래 탭 세 개 + 위에 덮는 상세 화면 두 개. 이 정도면 내비게이션 라이브러리 없이 충분하다 */
@Composable
fun AppRoot(c: AppContainer, openRecording: MutableStateFlow<String?>) {
    var tab by rememberSaveable { mutableStateOf(Tab.RECORD) }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var pcSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var pcSessionPc by rememberSaveable { mutableStateOf<String?>(null) }

    val pendingPair by c.pendingPair.collectAsState()
    LaunchedEffect(pendingPair) {
        if (pendingPair != null) {
            detailId = null
            pcSessionId = null
            tab = Tab.PC
        }
    }
    val open by openRecording.collectAsState()
    LaunchedEffect(open) {
        open?.let {
            tab = Tab.RECORD
            pcSessionId = null
            detailId = it
            openRecording.value = null
        }
    }

    BackHandler(enabled = detailId != null || pcSessionId != null || tab != Tab.RECORD) {
        when {
            detailId != null -> detailId = null
            pcSessionId != null -> pcSessionId = null
            else -> tab = Tab.RECORD
        }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = bd.bg,
            contentWindowInsets = WindowInsets(0.dp),
            bottomBar = {
                Column {
                    HorizontalDivider(color = bd.line)
                    NavigationBar(containerColor = bd.bg, tonalElevation = 0.dp) {
                        Tab.entries.forEach { t ->
                            NavigationBarItem(
                                selected = tab == t,
                                onClick = { tab = t },
                                icon = { BdIcon(t.icon, null, tint = if (tab == t) bd.accent else bd.muted) },
                                label = { Text(t.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedTextColor = bd.accent,
                                    unselectedTextColor = bd.muted,
                                    indicatorColor = bd.accentSoft,
                                ),
                            )
                        }
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad)) {
                when (tab) {
                    Tab.RECORD -> HomeScreen(c, onOpen = { detailId = it })
                    Tab.PC -> PcScreen(c, onOpenSession = { pc, sid -> pcSessionPc = pc; pcSessionId = sid })
                    Tab.SETTINGS -> SettingsScreen(c)
                }
            }
        }
        detailId?.let { id -> DetailScreen(c, id, onBack = { detailId = null }) }
        pcSessionId?.let { id -> pcSessionPc?.let { pc -> PcSessionScreen(c, pc, id, onBack = { pcSessionId = null }) } }
    }
}
