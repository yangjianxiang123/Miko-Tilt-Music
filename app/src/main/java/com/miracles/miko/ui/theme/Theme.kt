package com.miracles.miko

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// ============================================================================
// 配色：暖紫 + 珊瑚粉
//   背景图 bg.jpeg 会透过各层半透明表面显示出来，
//   因此文字统一使用高对比度的深紫灰，强调色用醒目的洋红 / 珊瑚色。
// ============================================================================

val Ink = Color(0xFF2E2440)          // 主文字：深紫墨
val InkSoft = Color(0xFF6B5F7E)      // 次要文字：灰紫
val Accent = Color(0xFFB33B8F)       // 强调色：洋红
val AccentDeep = Color(0xFF7A2263)   // 强调色深色版
val Mint = Color(0xFF1F7A5C)         // 「运行中」状态
val Ember = Color(0xFFB3261E)        // 「已停止」/ 错误状态
val Link = Color(0xFF6B3FA0)         // 底部署名链接
val LinkSoft = Color(0xFF8A7DA0)     // 署名前的「Made by」

private val LightColors = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF7E3F1),
    onPrimaryContainer = AccentDeep,
    secondary = Link,
    onSecondary = Color.White,
    background = Color(0x00FFFFFF),
    onBackground = Ink,
    surface = Color(0xF2FFFFFF),
    onSurface = Ink,
    surfaceVariant = Color(0xFFEADFF2),
    onSurfaceVariant = InkSoft,
    outline = Color(0xFF9C8CB0),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB1E1),
    onPrimary = Color(0xFF4A1240),
    primaryContainer = Color(0xFF6E2D5F),
    onPrimaryContainer = Color(0xFFFFD8EE),
    secondary = Color(0xFFD6BBFF),
    onSecondary = Color(0xFF341A52),
    background = Color(0x00000000),
    onBackground = Color(0xFFF6ECF6),
    surface = Color(0xF21E1626),
    onSurface = Color(0xFFF6ECF6),
    surfaceVariant = Color(0xFF4A3B57),
    onSurfaceVariant = Color(0xFFD9CBE4),
    outline = Color(0xFF9C8CB0),
)

/** 中文字重/行高单独调过的排版。 */
private val MikoTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 44.sp,
        lineHeight = 52.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
    ),
)

/**
 * 应用主题：Material3 配色 + 中文排版。
 *
 * [colorScheme] 为空时使用内置的樱花粉紫配色；
 * 传入了从背景图生成的配色时，界面整体会"跟着壁纸走"。
 *
 * Surface 使用半透明底色，背景图透过卡片显示；
 * 页面最外层另有一层竖向渐变遮罩，保证浅色 / 深色模式下文字对比度都足够。
 */
@Composable
fun MikoTheme(
    darkTheme: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    colorScheme: ColorScheme? = null,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = colorScheme ?: if (darkTheme) DarkColors else LightColors,
        typography = MikoTypography,
        content = content,
    )
}
