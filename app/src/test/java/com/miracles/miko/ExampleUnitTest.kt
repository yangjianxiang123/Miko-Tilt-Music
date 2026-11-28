package com.miracles.miko

import org.junit.Assert.assertEquals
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
}
