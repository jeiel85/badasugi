package com.jeiel85.badasugi.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** 화자 한 사람의 색종이와 그 위에 쓰는 글자색 */
@Immutable
data class Paper(val color: Color, val ink: Color)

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
    val onAccent: Color,
    val accentSoft: Color,
    /** 형광펜 · 잠시 멈춤 바탕과 그 위의 글자 */
    val mark: Color,
    val onMark: Color,
    /** 중요 표시 별 */
    val star: Color,
    val rec: Color,
    /** 녹음 중 바탕 (두 테마 같음, 위의 글자는 흰색) */
    val recPaper: Color,
    val ok: Color,
    val warn: Color,
    /** 그림이 놓이는 칠판 (위의 글자는 흰색) */
    val board: Color,
    val papers: List<Paper>,
)

private val Ink = Color(0xFF10261D)
private val White = Color(0xFFFFFFFF)

/** 밝은 테마 — 도화지 */
val LightBd = BdColors(
    bg = Color(0xFFEDF1EC),
    surface = White,
    elev = White,
    sunken = Color(0xFFE0E7DF),
    line = Color(0xFFD5DDD4),
    lineStrong = Color(0xFFB1BFB3),
    text = Ink,
    text2 = Color(0xFF3B5046),
    muted = Color(0xFF566A5F),
    accent = Color(0xFF0F5C43),
    onAccent = White,
    accentSoft = Color(0xFFD3E5DA),
    mark = Color(0xFFFFD84A),
    onMark = Ink,
    star = Color(0xFFC98A00),
    rec = Color(0xFFD3261A),
    recPaper = Color(0xFFD3261A),
    ok = Color(0xFF147A4B),
    warn = Color(0xFF8A5A00),
    board = Color(0xFF0F5C43),
    papers = listOf(
        Paper(Color(0xFF2B63F0), White), Paper(Color(0xFFFF7A2F), Ink), Paper(Color(0xFFFF9CC2), Ink), Paper(Color(0xFF8CCB3F), Ink),
        Paper(Color(0xFF7A5AE0), White), Paper(Color(0xFF5CC3F2), Ink), Paper(Color(0xFF0C7F72), White), Paper(Color(0xFFE0A100), Ink),
        Paper(Color(0xFFB0256B), White), Paper(Color(0xFF8F5A31), White),
    ),
)

/** 어두운 테마 — 칠판. accent 는 노란 분필이라 그 위의 글자는 짙은 색(onAccent)이다 */
val DarkBd = BdColors(
    bg = Color(0xFF0F231C),
    surface = Color(0xFF173027),
    elev = Color(0xFF21402F),
    sunken = Color(0xFF0A1A14),
    line = Color(0x1CEFF5EF),        // 분필 11%
    lineStrong = Color(0x38EFF5EF),  // 분필 22%
    text = Color(0xFFEFF5EF),
    text2 = Color(0xFFC5D3C9),
    muted = Color(0xFF93A89B),
    accent = Color(0xFFFFD84A),
    onAccent = Ink,
    accentSoft = Color(0x26FFD84A),  // accent 15%
    mark = Color(0xFFFFD84A),
    onMark = Ink,
    star = Color(0xFFFFD84A),
    rec = Color(0xFFFF806D),         // 떠 있는 메뉴(elev) 위에서도 4.5:1 을 넘게 PC 보다 살짝 밝다
    recPaper = Color(0xFFD3261A),
    ok = Color(0xFF6FD69C),
    warn = Color(0xFFFFC629),
    board = Color(0xFF17493A),
    papers = listOf(
        Color(0xFF7FA6FF), Color(0xFFFF9457), Color(0xFFFFACCD), Color(0xFFA4DC5C), Color(0xFFB29CFF),
        Color(0xFF7FD2F7), Color(0xFF45C4B4), Color(0xFFEFB92E), Color(0xFFF07DB4), Color(0xFFD3A074),
    ).map { Paper(it, Ink) },
)

/** 화자 번호의 색종이 — ui/style.css 의 --p0 ~ --p9 와 같은 차례 */
fun BdColors.paper(no: Int?): Paper = papers[(no ?: 0).mod(papers.size)]
