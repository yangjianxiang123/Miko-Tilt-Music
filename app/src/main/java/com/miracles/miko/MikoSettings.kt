package com.miracles.miko

import android.content.Context
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 倾斜切歌的可调参数。
 *
 * 参数保存在 SharedPreferences 里，Activity 与前台服务各自读取，
 * 每次界面改动都会立即写入，服务端通过内容观察者实时收到变化，
 * 因此服务进程被回收重启后参数依然生效（原 Java 版用的是静态字段，重启后会丢失）。
 */
class MikoSettings private constructor(context: Context) {

    /** App 主线程上观察到的设置对象；服务自己的线程上单独构造，互不影响。 */
    val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * 当前阈值（加速度 m/s²，越大越不灵敏）。
     */
    var threshold: Float
        get() = prefs.getFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD)
        set(value) = prefs.edit().putFloat(KEY_THRESHOLD, value).apply()

    /**
     * 当前防抖间隔（毫秒）。
     */
    var debounceMillis: Long
        get() = prefs.getLong(KEY_DEBOUNCE, DEFAULT_DEBOUNCE_MILLIS)
        set(value) = prefs.edit().putLong(KEY_DEBOUNCE, value).apply()

    /**
     * 是否交换左右方向（默认：右倾下一曲 / 左倾上一曲）。
     */
    var isReversed: Boolean
        get() = prefs.getBoolean(KEY_REVERSED, false)
        set(value) = prefs.edit().putBoolean(KEY_REVERSED, value).apply()

    fun resetToDefaults() {
        prefs.edit()
            .putFloat(KEY_THRESHOLD, DEFAULT_THRESHOLD)
            .putLong(KEY_DEBOUNCE, DEFAULT_DEBOUNCE_MILLIS)
            .putBoolean(KEY_REVERSED, false)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "miko_settings"
        private const val KEY_THRESHOLD = "threshold"
        private const val KEY_DEBOUNCE = "debounce_millis"
        private const val KEY_REVERSED = "reversed"

        const val DEFAULT_THRESHOLD = 3.0f
        const val DEFAULT_DEBOUNCE_MILLIS = 1000L

        /** 灵敏度滑块的进度(0..75) -> 阈值(m/s²)：0.5 ~ 8.0。 */
        const val THRESHOLD_MIN = 0.5f
        const val THRESHOLD_STEP = 0.1f
        const val THRESHOLD_MAX_PROGRESS = 75

        /** 防抖滑块进度(0..25) -> 0.5 ~ 3.0 秒。 */
        const val DEBOUNCE_MIN_SECONDS = 0.5f
        const val DEBOUNCE_STEP_SECONDS = 0.1f
        const val DEBOUNCE_MAX_PROGRESS = 25

        fun thresholdForProgress(progress: Int): Float = THRESHOLD_MIN + progress * THRESHOLD_STEP

        // 用 roundToInt 而不是 toInt：0.5 + 2 * 0.1 = 0.70000005 之类的浮点误差
        // 若直接截断会倒退一格，导致滑动条位置跳动。
        fun progressForThreshold(threshold: Float): Int =
            ((threshold - THRESHOLD_MIN) / THRESHOLD_STEP).roundToInt()
                .coerceIn(0, THRESHOLD_MAX_PROGRESS)

        fun debounceSecondsForProgress(progress: Int): Float =
            DEBOUNCE_MIN_SECONDS + progress * DEBOUNCE_STEP_SECONDS

        fun progressForDebounceMillis(millis: Long): Int =
            ((millis / 1000f - DEBOUNCE_MIN_SECONDS) / DEBOUNCE_STEP_SECONDS).roundToInt()
                .coerceIn(0, DEBOUNCE_MAX_PROGRESS)

        @Volatile
        private var appInstance: MikoSettings? = null

        /** 仅可在主线程调用（依赖 Looper.getMainLooper()）。 */
        fun get(context: Context): MikoSettings =
            appInstance ?: synchronized(this) {
                appInstance ?: MikoSettings(context).also { appInstance = it }
            }

        /** 任意线程可用，用于服务侧读取设置。 */
        fun create(context: Context): MikoSettings = MikoSettings(context)
    }
}

/**
 * 供界面实时显示倾斜角度用的加速度传感器读取工具。
 * 线性低通滤波（alpha = 0.25），X 轴倾角左右对称。
 */
class TiltDisplayReader(
    context: Context,
    private val onAngleChanged: (angleDegrees: Float) -> Unit,
    private val onSensorUnavailable: () -> Unit,
) {
    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer =
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var smoothedTiltDegrees = 0f
    private var isFirstRead = true

    private val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
            val tiltDegrees = tiltDegreesFromX(event.values[0])
            if (isFirstRead) {
                smoothedTiltDegrees = tiltDegrees
                isFirstRead = false
            } else {
                smoothedTiltDegrees =
                    DISPLAY_FILTER_ALPHA * tiltDegrees +
                        (1 - DISPLAY_FILTER_ALPHA) * smoothedTiltDegrees
            }
            onAngleChanged(smoothedTiltDegrees)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** 返回 false 表示设备没有加速度传感器。 */
    fun start(): Boolean {
        val manager = sensorManager ?: return false
        val sensor = accelerometer ?: return false
        isFirstRead = true
        smoothedTiltDegrees = 0f
        val registered =
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        if (!registered) onSensorUnavailable()
        return registered
    }

    fun stop() {
        sensorManager?.unregisterListener(listener)
    }
}

/** 把 X 轴加速度换算成倾斜角（度）：左倾为负，右倾为正。 */
fun tiltDegreesFromX(rawX: Float): Float {
    val clamped = rawX.coerceIn(-GRAVITY, GRAVITY)
    return Math.toDegrees(kotlin.math.asin(clamped / GRAVITY).toDouble()).toFloat()
}

const val GRAVITY = 9.81f
private const val DISPLAY_FILTER_ALPHA = 0.25f

/** 服务状态的提示语气，界面据此挑选颜色。 */
enum class StatusKind { RUNNING, STOPPED }

/**
 * 主界面 UI 状态（Compose 用），把当前设置映射成可展示的数值和文案。
 */
class UiState(private val settings: MikoSettings) {

    var thresholdProgress by mutableFloatStateOf(
        MikoSettings.progressForThreshold(settings.threshold).toFloat()
    )

    var debounceProgress by mutableFloatStateOf(
        MikoSettings.progressForDebounceMillis(settings.debounceMillis).toFloat()
    )

    var isReversed by mutableStateOf(settings.isReversed)

    var tiltDegrees by mutableFloatStateOf(0f)

    /** null 表示尚未收到任何传感器回调；false 表示设备没有加速度传感器。 */
    var isSensorAvailable by mutableStateOf<Boolean?>(null)

    var isServiceRunning by mutableStateOf(MusicControlService.isRunning)

    val threshold: Float get() = MikoSettings.thresholdForProgress(thresholdProgress.toInt())
    val thresholdDegrees: Float get() = tiltDegreesFromX(threshold)
    val debounceSeconds: Float
        get() = MikoSettings.debounceSecondsForProgress(debounceProgress.toInt())

    val thresholdLabel: String
        get() = String.format(Locale.US, "阈值 %.1f（倾斜约 %.1f° 触发）", threshold, thresholdDegrees)

    val debounceLabel: String
        get() = String.format(Locale.US, "当前间隔：%.1f 秒", debounceSeconds)

    val tiltLabel: String
        get() = when (isSensorAvailable) {
            false -> "无加速度传感器"
            null -> "--°"
            else -> String.format(Locale.US, "%+.1f°", tiltDegrees)
        }

    val directionLabel: String
        get() = if (isReversed) {
            "已交换：左倾下一曲 / 右倾上一曲"
        } else {
            "正常：右倾下一曲 / 左倾上一曲"
        }

    /** 服务状态对应的提示语气。 */
    val statusKind: StatusKind
        get() = if (isServiceRunning) StatusKind.RUNNING else StatusKind.STOPPED

    /** 滑块进度变化：立即写入阈值（保存为 0.5 ~ 8.0 m/s²）。 */
    fun onThresholdProgressChanged(progress: Float) {
        thresholdProgress = progress
        settings.threshold = MikoSettings.thresholdForProgress(progress.toInt())
    }

    /** 滑块进度变化：立即写入防抖毫秒数（保存为 500 ~ 3000 ms）。 */
    fun onDebounceProgressChanged(progress: Float) {
        debounceProgress = progress
        settings.debounceMillis =
            (MikoSettings.debounceSecondsForProgress(progress.toInt()) * 1000).toLong()
    }

    fun onReversedChanged(reversed: Boolean) {
        isReversed = reversed
        settings.isReversed = reversed
    }

    fun onTiltChanged(degrees: Float) {
        isSensorAvailable = true
        tiltDegrees = degrees
    }

    fun onSensorUnavailable() {
        isSensorAvailable = false
    }

    fun refreshServiceState() {
        isServiceRunning = MusicControlService.isRunning
    }

    /** 从 SharedPreferences 重新读取全部设置（例如"恢复默认设置"之后）。 */
    fun rereadSettings() {
        thresholdProgress = MikoSettings.progressForThreshold(settings.threshold).toFloat()
        debounceProgress = MikoSettings.progressForDebounceMillis(settings.debounceMillis).toFloat()
        isReversed = settings.isReversed
    }
}

/**
 * 服务运行状态轮询器：前台服务可能在通知栏被停掉或异常退出，
 * 而 Activity 只是在 onResume 时查一次；这里用主线程 Handler 每 500ms 同步一次按钮状态。
 */
class ServiceStatePoller(
    private val onState: () -> Unit,
    private val intervalMillis: Long = 500L,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var wasRunning = false
    private val runnable = object : Runnable {
        override fun run() {
            val running = MusicControlService.isRunning
            if (running != wasRunning) {
                wasRunning = running
                onState()
            }
            handler.postDelayed(this, intervalMillis)
        }
    }

    fun start() {
        wasRunning = MusicControlService.isRunning
        handler.removeCallbacks(runnable)
        handler.post(runnable)
    }

    fun stop() {
        handler.removeCallbacks(runnable)
    }
}
