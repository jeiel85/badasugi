package com.jeiel85.badasugi.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** DESIGN.md 의 색 토큰을 그대로 옮긴 것. 화면 코드는 이 이름으로만 색을 쓴다 */
@Immutable
data class BdColors(
    val bg: Color,
    val surface: Color,
    val elev: Color,
    val sunken: Color,
    val line: Color,
    val lineStrong: Color,
    val text: Color,
    val text2: Color,
    val muted: Color,
    val accent: Color,
    val accentSoft: Color,
    val rec: Color,
    val ok: Color,
    val warn: Color,
)

val LightBd = BdColors(
    bg = Color(0xFFF5F5F5),
    surface = Color(0xFFFFFFFF),
    elev = Color(0xFFFFFFFF),
    sunken = Color(0xFFEDECEA),
    line = Color(0xFFE7E5E4),
    lineStrong = Color(0xFFD6D3D1),
    text = Color(0xFF0C0A09),
    text2 = Color(0xFF4E4E4E),
    muted = Color(0xFF716B63),
    accent = Color(0xFF292524),      // 먹색 — 위에 얹는 글자는 colorScheme.onPrimary
    accentSoft = Color(0x12292524),  // accent 7%
    rec = Color(0xFFDC2626),
    ok = Color(0xFF15803D),
    warn = Color(0xFFA16207),
)

val DarkBd = BdColors(
    bg = Color(0xFF0C0A09),
    surface = Color(0xFF1C1917),
    elev = Color(0xFF292524),
    sunken = Color(0xFF161412),
    line = Color(0x14FFFFFF),        // 흰색 8%
    lineStrong = Color(0x26FFFFFF),  // 흰색 15%
    text = Color(0xFFF5F5F4),
    text2 = Color(0xFFD6D3D1),
    muted = Color(0xFFA8A29E),
    accent = Color(0xFFF5F5F4),
    accentSoft = Color(0x1AF5F5F4),  // accent 10%
    rec = Color(0xFFF2555A),
    ok = Color(0xFF4CC38A),
    warn = Color(0xFFE2B04A),
)

/** 화자 표지 색 (점 · 칩에만) — ui/app.js COLORS 와 같은 순서 */
val SpeakerColors = listOf(
    Color(0xFF5B74D6), Color(0xFF2F9A8C), Color(0xFFC08A3E), Color(0xFFB0628C), Color(0xFF6F9440),
    Color(0xFF8A6FC6), Color(0xFF3F8CBF), Color(0xFFC46B4F), Color(0xFF7D8291), Color(0xFF9C8A3A),
)

fun speakerColor(no: Int?): Color = SpeakerColors[((no ?: 0) % SpeakerColors.size + SpeakerColors.size) % SpeakerColors.size]
