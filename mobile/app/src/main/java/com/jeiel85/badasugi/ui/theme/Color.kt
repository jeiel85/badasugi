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
    bg = Color(0xFFFAFAF9),
    surface = Color(0xFFFFFFFF),
    elev = Color(0xFFFFFFFF),
    sunken = Color(0xFFF3F3F1),
    line = Color(0x12000000),        // 검정 7%
    lineStrong = Color(0x1F000000),  // 검정 12%
    text = Color(0xFF1C1917),
    text2 = Color(0xFF57534E),
    muted = Color(0xFF8C8782),
    accent = Color(0xFF3358D4),
    accentSoft = Color(0x143358D4),  // accent 8%
    rec = Color(0xFFE5484D),
    ok = Color(0xFF2F9E6E),
    warn = Color(0xFFB7791F),
)

val DarkBd = BdColors(
    bg = Color(0xFF121214),
    surface = Color(0xFF18181B),
    elev = Color(0xFF1F1F23),
    sunken = Color(0xFF151517),
    line = Color(0x0FFFFFFF),        // 흰색 6%
    lineStrong = Color(0x1CFFFFFF),  // 흰색 11%
    text = Color(0xFFEDEDEF),
    text2 = Color(0xFFB4B4BB),
    muted = Color(0xFF7C7C84),
    accent = Color(0xFF8DA4EF),
    accentSoft = Color(0x1F8DA4EF),  // accent 12%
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
