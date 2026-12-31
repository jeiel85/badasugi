package com.jeiel85.badasugi.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.jeiel85.badasugi.R

val LocalBd = staticCompositionLocalOf { LightBd }

/** 지금 테마의 토큰 */
val bd: BdColors @Composable get() = LocalBd.current

/** 짧고 큰 제목 글꼴 — 종이를 오린 듯한 Paperlogy 8 ExtraBold (SIL OFL 1.1, ui/fonts/LICENSE-Paperlogy.txt) */
val Display = FontFamily(Font(R.font.paperlogy_extrabold, FontWeight.ExtraBold))
// 획이 굵어 자간을 더 줄이면 숫자가 붙는다 — 큰 글자만 아주 조금 좁힌다
private val display = TextStyle(fontFamily = Display, fontWeight = FontWeight.ExtraBold)

private val BdTypography = Typography(
    // 녹음 시계 · 첫 화면 안내 · 화면 제목 · 묶음 제목 — 사람이 쓴 글(회의 제목)에는 쓰지 않는다
    // 시계: 4 와 : 이 붙지 않게 조금 벌린다
    displayLarge = display.copy(fontSize = 76.sp, lineHeight = 84.sp, letterSpacing = 0.03.em),
    displaySmall = display.copy(fontSize = 38.sp, lineHeight = 45.sp, letterSpacing = (-0.015).em),
    headlineMedium = display.copy(fontSize = 25.sp, lineHeight = 32.sp),
    headlineSmall = display.copy(fontSize = 18.sp, lineHeight = 24.sp),
    titleLarge = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.02).em),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    // 본문(발화) 15 · 줄 높이 1.7
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 25.5.sp),
    // 목록 · 설정 (휴대폰은 읽기 쉽게 14)
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    // 설명 12
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.5.sp, lineHeight = 15.sp),
)

/** 색종이(DESIGN.md) — dynamic color(배경화면 색)는 쓰지 않는다 */
@Composable
fun BadasugiTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val t = if (dark) DarkBd else LightBd
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = t.accent,
        onPrimary = t.onAccent,
        primaryContainer = t.accentSoft,
        onPrimaryContainer = t.text,
        secondary = t.text2,
        onSecondary = t.bg,
        secondaryContainer = t.accentSoft,
        onSecondaryContainer = t.text,
        tertiary = t.accent,
        background = t.bg,
        onBackground = t.text,
        surface = t.surface,
        onSurface = t.text,
        surfaceVariant = t.sunken,
        onSurfaceVariant = t.text2,
        surfaceContainerLowest = t.surface,
        surfaceContainerLow = t.surface,
        surfaceContainer = t.surface,
        surfaceContainerHigh = t.elev,
        surfaceContainerHighest = t.elev,
        surfaceTint = Color.Transparent,
        outline = t.lineStrong,
        outlineVariant = t.line,
        error = t.rec,
        onError = if (dark) DarkBd.onMark else Color.White,
        scrim = Color(0xFF092017).copy(alpha = 0.5f),
    )
    CompositionLocalProvider(LocalBd provides t) {
        MaterialTheme(colorScheme = scheme, typography = BdTypography, content = content)
    }
}
