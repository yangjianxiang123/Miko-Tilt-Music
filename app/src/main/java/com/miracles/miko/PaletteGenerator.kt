package com.miracles.miko

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 从背景图自动生成配色（类似 Material You 动态取色）。
 *
 * 做法：
 * 1. 把图片缩成很小的一对像素采样，挑出"有代表性"的主色（忽略极黑 / 极白 / 灰白）；
 * 2. 算出主色的色相 H、饱和度 S；
 * 3. 用 H 生成一整套 M3 语义色（主色、强调色、卡片底色都带一点主色倾向），
 *    明度按深浅模式固定，保证对比度。
 *
 * 这样无论用户选什么壁纸，界面配色都会"贴着壁纸走"，而生僻色也不会把界面弄脏：
 * 饱和度过低时自动补一点饱和，饱和度过高时压一压，避免刺眼。
 */
object PaletteGenerator {

    /** 抽取结果：主色相（0~360）与饱和度（0~1）。 */
    data class Seed(val hue: Float, val saturation: Float)

    /**
     * 从一批 ARGB 像素里提取种子色。
     * 返回 null 表示这批像素没有可用的颜色（例如纯灰、纯黑、纯白）。
     */
    fun seedFrom(pixels: IntArray): Seed? {
        // 按色相分桶累计权重，最后取权重最高的桶的平均值。
        // 这样少量但鲜明的颜色（比如樱花的花蕊、人物的蓝衣）不会被大片浅色淹没。
        val buckets = FloatArray(36) // 每 10° 一个桶
        val hueSum = FloatArray(36)
        val satSum = FloatArray(36)
        val weightSum = FloatArray(36)

        for (pixel in pixels) {
            val a = (pixel ushr 24) and 0xFF
            if (a < 0x80) continue

            val r = ((pixel shr 16) and 0xFF) / 255f
            val g = ((pixel shr 8) and 0xFF) / 255f
            val b = (pixel and 0xFF) / 255f

            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val diff = maxC - minC
            if (diff <= 0f) continue
            // 过暗的地方（阴影）、过亮的地方（高光）没有参考价值
            if (maxC < 0.15f || maxC > 0.95f) continue

            val sat = diff / maxC
            // 极浅的粉白（樱花背景）不参与，否则整张图会被"洗白"
            if (sat < 0.14f) continue

            val hue = when (maxC) {
                r -> ((g - b) / diff + if (g < b) 6f else 0f) * 60f
                g -> ((b - r) / diff + 2f) * 60f
                else -> ((r - g) / diff + 4f) * 60f
            }.let { if (it < 0f) it + 360f else it }

            val index = ((hue / 10f).toInt()).coerceIn(0, 35)
            // 鲜明的颜色权重更高；亮度中等的权重更高
            val weight = sat * sat * (1f - abs(maxC - 0.55f))
            buckets[index] += weight
            hueSum[index] += hue * weight
            satSum[index] += sat * weight
            weightSum[index] += weight
        }

        var best = 0
        for (i in buckets.indices) {
            if (buckets[i] > buckets[best]) best = i
        }
        if (weightSum[best] <= 0f) return null

        return Seed(
            hue = hueSum[best] / weightSum[best],
            saturation = satSum[best] / weightSum[best],
        )
    }

    /**
     * 根据种子色生成完整配色。
     *
     * @param isDark 是否深色模式
     * @param fallback 种子缺失时使用的默认色相（樱花粉紫）
     */
    fun colorScheme(seed: Seed?, isDark: Boolean, fallback: Seed = Seed(310f, 0.45f)): ColorScheme {
        val base = seed ?: fallback
        // 把饱和度收敛到舒适区间，避免壁纸是荧光色时界面也跟着刺眼
        val sat = base.saturation.coerceIn(0.28f, 0.72f)
        val hue = base.hue

        // 主色 / 强调色 / 第三色 在色相环上错开，形成层次
        val primaryHue = hue
        val secondaryHue = (hue + 40f) % 360f
        val tertiaryHue = (hue + 320f) % 360f

        return if (isDark) {
            darkColorScheme(
                primary = hsl(primaryHue, sat * 0.75f, 0.80f),
                onPrimary = hsl(primaryHue, sat * 0.85f, 0.18f),
                primaryContainer = hsl(primaryHue, sat * 0.7f, 0.35f),
                onPrimaryContainer = hsl(primaryHue, sat * 0.5f, 0.92f),
                secondary = hsl(secondaryHue, sat * 0.6f, 0.78f),
                onSecondary = hsl(secondaryHue, sat * 0.7f, 0.18f),
                tertiary = hsl(tertiaryHue, sat * 0.65f, 0.80f),
                background = Color.Transparent,
                onBackground = Color(0xFFF6ECF6),
                surface = hsl(primaryHue, min(sat, 0.30f), 0.10f).copy(alpha = 0.95f),
                onSurface = Color(0xFFF6ECF6),
                surfaceVariant = hsl(primaryHue, min(sat, 0.25f), 0.30f),
                onSurfaceVariant = Color(0xFFD9CBE4),
                outline = hsl(primaryHue, min(sat, 0.25f), 0.62f),
                error = Color(0xFFFFB4AB),
            )
        } else {
            lightColorScheme(
                primary = hsl(primaryHue, sat * 0.85f, 0.40f),
                onPrimary = Color.White,
                primaryContainer = hsl(primaryHue, sat * 0.6f, 0.92f),
                onPrimaryContainer = hsl(primaryHue, sat * 0.85f, 0.22f),
                secondary = hsl(secondaryHue, sat * 0.60f, 0.42f),
                onSecondary = Color.White,
                tertiary = hsl(tertiaryHue, sat * 0.65f, 0.42f),
                background = Color.Transparent,
                onBackground = hsl(primaryHue, min(sat, 0.35f), 0.17f),
                surface = hsl(primaryHue, min(sat, 0.20f), 1.0f).copy(alpha = 0.95f),
                onSurface = hsl(primaryHue, min(sat, 0.40f), 0.17f),
                surfaceVariant = hsl(primaryHue, min(sat, 0.35f), 0.91f),
                onSurfaceVariant = hsl(primaryHue, min(sat, 0.30f), 0.35f),
                outline = hsl(primaryHue, min(sat, 0.25f), 0.55f),
                error = Color(0xFFB3261E),
            )
        }
    }

    /**
     * HSL 转 Color。h 单位为度（0~360），s / l 为 0~1。
     */
    fun hsl(h: Float, s: Float, l: Float): Color {
        val hue = ((h % 360f) + 360f) % 360f
        val sat = s.coerceIn(0f, 1f)
        val light = l.coerceIn(0f, 1f)

        val c = (1f - abs(2f * light - 1f)) * sat
        val x = c * (1f - abs((hue / 60f) % 2f - 1f))
        val m = light - c / 2f

        val (r1, g1, b1) = when {
            hue < 60f -> Triple(c, x, 0f)
            hue < 120f -> Triple(x, c, 0f)
            hue < 180f -> Triple(0f, c, x)
            hue < 240f -> Triple(0f, x, c)
            hue < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Color(
            red = (r1 + m).coerceIn(0f, 1f),
            green = (g1 + m).coerceIn(0f, 1f),
            blue = (b1 + m).coerceIn(0f, 1f),
        )
    }

    /** 给主界面用的"运行中"绿色：保持语义不变，但稍微向主色相靠。 */
    fun successColor(seed: Seed?, isDark: Boolean): Color {
        val hue = seed?.hue ?: 150f
        // 在青绿附近找一个离主色不太远的色相，别跟主色抢
        val delta = ((150f - hue + 540f) % 360f) - 180f
        val mixed = hue + delta * 0.25f
        return if (isDark) hsl(mixed, 0.55f, 0.72f) else hsl(mixed, 0.55f, 0.32f)
    }

    /** 便捷：像素数组直接出配色。 */
    fun colorSchemeFromPixels(pixels: IntArray, isDark: Boolean): ColorScheme =
        colorScheme(seedFrom(pixels), isDark)
}
