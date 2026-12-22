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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val LocalBd = staticCompositionLocalOf { LightBd }

/** 지금 테마의 토큰 */
val bd: BdColors @Composable get() = LocalBd.current

private val BdTypography = Typography(
    // 큰 글씨일수록 가늘게, 700 이상은 쓰지 않는다 (DESIGN.md)
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    // 본문(발화) 15 · 줄 높이 1.7
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 25.5.sp),
    // 목록 · 설정 (휴대폰은 읽기 쉽게 14)
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    // 설명 12
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.5.sp, lineHeight = 15.sp),
)

/** 조용한 지면(DESIGN.md) — dynamic color(배경화면 색)는 쓰지 않는다 */
@Composable
fun BadasugiTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val t = if (dark) DarkBd else LightBd
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = t.accent,
        onPrimary = if (dark) DarkBd.bg else Color.White,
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
        onError = Color.White,
        scrim = Color.Black.copy(alpha = 0.4f),
    )
    CompositionLocalProvider(LocalBd provides t) {
        MaterialTheme(colorScheme = scheme, typography = BdTypography, content = content)
    }
}
