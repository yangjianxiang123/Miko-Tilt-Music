package com.miracles.miko

import android.content.Context
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.DrawableRes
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

    /**
     * 界面深浅主题。
     * 默认浅色（首次安装就是浅色，不跟随系统深色）；用户点切换按钮后固定为所选模式。
     */
    var themeMode: ThemeMode?
        get() = ThemeMode.fromId(prefs.getString(KEY_THEME_MODE, null))
        set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_THEME_MODE).apply()
            } else {
                prefs.edit().putString(KEY_THEME_MODE, value.id).apply()
            }
        }

    /** 界面实际采用的深浅模式。未手动设置过时默认浅色。 */
    fun effectiveDark(systemDark: Boolean): Boolean = when (themeMode) {
        ThemeMode.DARK -> true
        else -> false
    }

    /**
     * 当前选中的背景。
     * 内置背景用 [BuiltInBackground] 的 id 表示，用户图片用 `custom:<图片uri>` 表示。
     *
     * 注意：切到内置背景**不会**忘记用户选过的图片，见 [customBackgroundUri]。
     */
    var backgroundChoice: String
        get() = prefs.getString(KEY_BACKGROUND, null) ?: BuiltInBackground.DEFAULT.id
        set(value) = prefs.edit().putString(KEY_BACKGROUND, value).apply()

    /**
     * 用户最近一次选择的自定义图片 uri（可能当前并未使用）。
     *
     * 单独存一份，这样「切回内置背景 → 再想用自定义图片」时不用重新从相册挑，
     * 背景选择页也能一直显示这张图。
     */
    var customBackgroundUri: String?
        get() = prefs.getString(KEY_CUSTOM_BACKGROUND_URI, null)
        private set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_CUSTOM_BACKGROUND_URI).apply()
            } else {
                prefs.edit().putString(KEY_CUSTOM_BACKGROUND_URI, value).apply()
            }
        }

    /** 使用自定义图片作为背景（同时记住这张图）。 */
    fun setCustomBackground(uriString: String) {
        customBackgroundUri = uriString
        backgroundChoice = "$CUSTOM_PREFIX$uriString"
    }

    /** 切回内置背景，但保留已选过的自定义图片。 */
    fun useBuiltInBackground(background: BuiltInBackground) {
        backgroundChoice = background.id
    }

    /** 彻底清除自定义图片（连同记忆的 uri）。 */
    fun clearCustomBackground() {
        prefs.edit()
            .remove(KEY_CUSTOM_BACKGROUND_URI)
            .putString(KEY_BACKGROUND, BuiltInBackground.DEFAULT.id)
            .apply()
    }

    /**
     * 用户上一次是否开着服务。
     * 用于开机自启：只有用户主动开过服务才恢复，不做无条件后台自启。
     */
    var wasServiceRunning: Boolean
        get() = prefs.getBoolean(KEY_SERVICE_WAS_RUNNING, false)
        set(value) = prefs.edit().putBoolean(KEY_SERVICE_WAS_RUNNING, value).apply()

    /**
     * 保活开关：任务被划掉后是否尝试重启服务、开机是否自动恢复。
     * 默认开启，用户不希望后台常驻时可以关掉。
     */
    var keepAliveOnTaskRemoved: Boolean
        get() = prefs.getBoolean(KEY_KEEP_ALIVE, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_ALIVE, value).apply()

    /**
     * 倾斜检测用哪个轴：自动跟随系统 / 强制竖屏 / 强制横屏。
     * 默认自动。
     */
    var screenMode: ScreenMode
        get() = ScreenMode.fromId(prefs.getString(KEY_SCREEN_MODE, null))
        set(value) = prefs.edit().putString(KEY_SCREEN_MODE, value.id).apply()

    /**
     * 按背景缓存配色种子（JSON 形式的 `背景标识 -> hue,saturation`）。
     *
     * 每张壁纸的种子色只算一次就长期保存：冷启动、以及**切换壁纸后回到主界面**，
     * 都能在首帧直接命中缓存，不再出现"先显示默认色、几百毫秒后才变色"。
     */
    private fun paletteCacheMap(): MutableMap<String, String> {
        val raw = prefs.getString(KEY_PALETTE_CACHE, null) ?: return mutableMapOf()
        return runCatching {
            val obj = org.json.JSONObject(raw)
            mutableMapOf<String, String>().apply {
                obj.keys().forEach { key -> put(key, obj.getString(key)) }
            }
        }.getOrElse { mutableMapOf() }
    }

    /** 取某个背景已缓存的配色种子。 */
    fun cachedPaletteFor(backgroundKey: String): PaletteGenerator.Seed? {
        val raw = paletteCacheMap()[backgroundKey] ?: return null
        val parts = raw.split(',')
        if (parts.size != 2) return null
        val hue = parts[0].toFloatOrNull() ?: return null
        val sat = parts[1].toFloatOrNull() ?: return null
        return PaletteGenerator.Seed(hue, sat)
    }

    /** 缓存某个背景的配色种子。 */
    fun putCachedPalette(backgroundKey: String, seed: PaletteGenerator.Seed) {
        val map = paletteCacheMap()
        map[backgroundKey] = "${seed.hue},${seed.saturation}"
        val obj = org.json.JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        prefs.edit().putString(KEY_PALETTE_CACHE, obj.toString()).apply()
    }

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
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_BACKGROUND = "background"
        private const val KEY_CUSTOM_BACKGROUND_URI = "custom_background_uri"
        private const val KEY_PALETTE_CACHE = "palette_cache"
        private const val KEY_SERVICE_WAS_RUNNING = "service_was_running"
        private const val KEY_KEEP_ALIVE = "keep_alive"
        private const val KEY_SCREEN_MODE = "screen_mode"

        /** 用户自定义背景的前缀：custom:<content uri> */
        const val CUSTOM_PREFIX = "custom:"

        /** 默认背景（内置樱花图）的 id。 */
        const val DEFAULT_BACKGROUND_ID = "blue_sky"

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
 * 界面深浅主题。
 *
 * 只保留「浅色 / 深色」两种手动模式；没有手动选择过时跟随系统（见 [MikoSettings.themeMode] 为 null）。
 */
enum class ThemeMode(val id: String, val label: String) {
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    /** 切换按钮：浅色 ↔ 深色。 */
    fun toggle(): ThemeMode = if (this == LIGHT) DARK else LIGHT

    companion object {
        fun fromId(id: String?): ThemeMode? = when (id) {
            LIGHT.id -> LIGHT
            DARK.id -> DARK
            else -> null
        }
    }
}

/**
 * 倾斜检测使用的坐标轴。
 *
 * 加速度传感器的坐标系**不随屏幕旋转**，永远以手机的自然方向（竖屏）为准。
 * 所以横屏拿手机时，物理上的"左右歪"对应的其实是 Y 轴，而不是 X 轴。
 *
 * - [AUTO]：跟随系统旋转自动切换（打游戏锁屏向时可能检测不到，需要手动指定）
 * - [PORTRAIT]：固定用 X 轴
 * - [LANDSCAPE]：固定用 Y 轴
 */
enum class ScreenMode(val id: String, val label: String) {
    AUTO("auto", "自动"),
    PORTRAIT("portrait", "竖屏"),
    LANDSCAPE("landscape", "横屏");

    companion object {
        fun fromId(id: String?): ScreenMode =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

/**
 * 内置背景。
 *
 * [resId] 是壁纸图片资源；[windowThemeBackground] 标记它是否作为启动窗口背景。
 */
enum class BuiltInBackground(
    val id: String,
    val label: String,
    @DrawableRes val resId: Int,
) {
    BLUE_SKY("blue_sky", "Arona", R.drawable.bg_1),
    MAID("maid", "Plana", R.drawable.bg_2),
    SHIROKO("shiroko", "KEY", R.drawable.bg_3),
    HINA("hina", "柯伊", R.drawable.bg_4),
    EYE("eye", "爱丽丝", R.drawable.bg_5),
    GRADIENT("gradient", "纯色", 0);

    /** 是否为纯色背景（没有图片资源）。 */
    val isGradient: Boolean get() = resId == 0

    companion object {
        /** 默认背景。 */
        val DEFAULT = BLUE_SKY

        /** 纯色背景的配色（浅色模式直接使用，深色模式压暗）。 */
        val SOLID_COLOR = androidx.compose.ui.graphics.Color(0xFFB4CFE4)

        /** 纯色背景对应的配色种子（由 #B4CFE4 换算：色相约 207°、饱和度约 0.44）。 */
        val SOLID_SEED = PaletteGenerator.Seed(207f, 0.44f)

        fun fromId(id: String?): BuiltInBackground =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/**
 * 解析设置里的背景选择。
 */
sealed interface BackgroundSelection {
    data class BuiltIn(val background: BuiltInBackground) : BackgroundSelection

    data class Custom(val uri: String) : BackgroundSelection

    companion object {
        fun parse(choice: String): BackgroundSelection =
            if (choice.startsWith(MikoSettings.CUSTOM_PREFIX)) {
                Custom(choice.removePrefix(MikoSettings.CUSTOM_PREFIX))
            } else {
                BuiltIn(BuiltInBackground.fromId(choice))
            }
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

    /** 倾斜检测的方向：自动 / 竖屏 / 横屏。 */
    var screenMode by mutableStateOf(settings.screenMode)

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

    fun onScreenModeChanged(mode: ScreenMode) {
        screenMode = mode
        settings.screenMode = mode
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
        screenMode = settings.screenMode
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
