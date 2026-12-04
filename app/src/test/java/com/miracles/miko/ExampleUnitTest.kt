package com.miracles.miko

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本地单元测试（在开发机上运行，不需要设备）。
 *
 * 覆盖滑块进度与阈值 / 防抖秒数之间的换算，以及倾角换算与方向取反逻辑。
 */
class ExampleUnitTest {

    @Test
    fun addition_isCorrect() {
        assertEquals(4, 2 + 2)
    }

    @Test
    fun thresholdProgress_roundTrip() {
        // 默认进度 25 -> 阈值 3.0（与原 Java 版 progress * 0.1 + 0.5 一致）
        assertEquals(3.0f, MikoSettings.thresholdForProgress(25), 0.0001f)
        assertEquals(0.5f, MikoSettings.thresholdForProgress(0), 0.0001f)
        assertEquals(8.0f, MikoSettings.thresholdForProgress(MikoSettings.THRESHOLD_MAX_PROGRESS), 0.0001f)
        for (progress in 0..MikoSettings.THRESHOLD_MAX_PROGRESS) {
            assertEquals(
                progress,
                MikoSettings.progressForThreshold(MikoSettings.thresholdForProgress(progress)),
            )
        }
    }

    @Test
    fun debounceProgress_roundTrip() {
        // 默认进度 5 -> 1.0 秒
        assertEquals(1.0f, MikoSettings.debounceSecondsForProgress(5), 0.0001f)
        assertEquals(0.5f, MikoSettings.debounceSecondsForProgress(0), 0.0001f)
        assertEquals(3.0f, MikoSettings.debounceSecondsForProgress(25), 0.0001f)
        for (progress in 0..MikoSettings.DEBOUNCE_MAX_PROGRESS) {
            assertEquals(
                progress,
                MikoSettings.progressForDebounceMillis(
                    (MikoSettings.debounceSecondsForProgress(progress) * 1000).toLong(),
                ),
            )
        }
    }

    @Test
    fun tiltDegreesFromX_clampsAndMapsDirection() {
        assertEquals(0f, tiltDegreesFromX(0f), 0.0001f)
        assertEquals(90f, tiltDegreesFromX(9.81f), 0.01f)
        assertEquals(-90f, tiltDegreesFromX(-9.81f), 0.01f)
        // 超过 1g 的读数会被限制在 ±90°
        assertEquals(90f, tiltDegreesFromX(50f), 0.0001f)
        assertEquals(-90f, tiltDegreesFromX(-50f), 0.0001f)
        assertTrue(tiltDegreesFromX(9.81f / 2) in 29f..31f)
    }

    // ---------------------------------------------------------------------
    // 取色（配色跟随壁纸）
    // ---------------------------------------------------------------------

    @Test
    fun seedFrom_findsDominantHue() {
        // 大片浅粉白 + 少量饱和紫蓝：应该取到紫蓝那一簇，而不是被浅色淹没
        val pixels = IntArray(200) { index ->
            if (index < 180) argb(0xFFF7E3F1) else argb(0xFF5B4B9C)
        }
        val seed = PaletteGenerator.seedFrom(pixels)
        assertNotNull(seed)
        // 蓝紫色相大约在 240~260 之间
        assertTrue("色相=${seed!!.hue}", seed.hue in 225f..275f)
    }

    @Test
    fun seedFrom_ignoresGrayscale() {
        val grays = intArrayOf(
            argb(0xFF808080),
            argb(0xFF202020),
            argb(0xFFF0F0F0),
            argb(0xFFB0B0B0),
        )
        assertNull(PaletteGenerator.seedFrom(grays))
    }

    @Test
    fun seedFrom_emptyInputReturnsNull() {
        assertNull(PaletteGenerator.seedFrom(IntArray(0)))
    }

    @Test
    fun colorScheme_producesDistinctModeSchemes() {
        val seed = PaletteGenerator.Seed(200f, 0.6f) // 青蓝
        val light = PaletteGenerator.colorScheme(seed, isDark = false)
        val dark = PaletteGenerator.colorScheme(seed, isDark = true)

        assertNotEquals(light.primary, dark.primary)
        assertNotEquals(light.surface, dark.surface)
        // 主色相应该落在青蓝范围
        assertTrue(light.primary.blue > light.primary.red)
    }

    @Test
    fun colorScheme_fallbackWhenSeedMissing() {
        val scheme = PaletteGenerator.colorScheme(null, isDark = false)
        // 没有可用种子色时回落到默认粉紫，而不是崩掉
        assertTrue(scheme.primary.red > scheme.primary.green)
    }

    @Test
    fun hsl_extremesAreClamped() {
        val white = PaletteGenerator.hsl(0f, 0f, 1f)
        val black = PaletteGenerator.hsl(0f, 0f, 0f)
        assertEquals(1f, white.red, 0.001f)
        assertEquals(0f, black.red, 0.001f)
    }

    private fun argb(value: Long): Int = value.toInt()

    // ---------------------------------------------------------------------
    // 屏幕方向：竖屏取 X 轴，横屏取 Y 轴
    // ---------------------------------------------------------------------

    @Test
    fun tiltValue_picksXAxisInPortrait() {
        // 竖屏：手机左右歪体现在 X 轴上
        val values = floatArrayOf(3.5f, 7.2f, 9.8f)
        assertEquals(3.5f, tiltValueFor(values, landscape = false), 0.0001f)
    }

    @Test
    fun tiltValue_picksYAxisInLandscape() {
        // 横屏：左右歪体现在 Y 轴上，X 轴此时代表屏幕的上下方向
        val values = floatArrayOf(3.5f, 7.2f, 9.8f)
        assertEquals(7.2f, tiltValueFor(values, landscape = true), 0.0001f)
    }

    @Test
    fun tiltValue_landscapeIgnoresPortraitAxis() {
        // 横屏时 X 轴变化不应影响结果（否则横屏会变成上下倾斜触发）
        val a = tiltValueFor(floatArrayOf(0f, 5f, 9.8f), landscape = true)
        val b = tiltValueFor(floatArrayOf(9f, 5f, 9.8f), landscape = true)
        assertEquals(a, b, 0.0001f)
    }

    @Test
    fun screenMode_roundTripsAndDefaultsToAuto() {
        assertEquals(ScreenMode.AUTO, ScreenMode.fromId(null))
        assertEquals(ScreenMode.AUTO, ScreenMode.fromId("unknown"))
        for (mode in ScreenMode.entries) {
            assertEquals(mode, ScreenMode.fromId(mode.id))
        }
    }
}