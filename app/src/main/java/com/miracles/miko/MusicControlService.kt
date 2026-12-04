package com.miracles.miko

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.session.MediaSession
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.Surface
import androidx.core.app.NotificationCompat
import kotlin.math.abs

/**
 * 前台服务：通知栏常驻保活，后台持续监听加速度传感器，左右倾斜切换音乐。
 *
 * ## 保活策略（保守版）
 *
 * 核心逻辑与 v1.0.1 保持一致，只加了两个**低风险**的改进：
 *
 * 1. **部分唤醒锁**：熄屏后 CPU 不再休眠，传感器持续上报。
 *    这是"放一会儿就没反应"最常见的原因。
 * 2. **心跳重新注册传感器**：每 60 秒检查一次，如果超过 2 分钟没收到传感器数据，
 *    就重新注册监听。只做这一件事，不碰前台状态，避免引入新问题。
 *
 * 翻屏亮屏时也会重置一次传感器（部分 ROM 熄屏会停掉传感器）。
 *
 * 明确**不做**的事（之前试过，反而导致服务异常）：
 * - 不在心跳里重复调用 startForeground()（会抛 RemoteServiceException 杀掉服务）
 * - 不做开机自启 / 闹钟拉起（增加复杂度，且部分 ROM 限制严格）
 */
class MusicControlService : Service(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private lateinit var audioManager: AudioManager
    private lateinit var settings: MikoSettings
    private lateinit var displayManager: DisplayManager
    private var accelerometer: Sensor? = null
    private var mediaSession: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val handler = Handler(Looper.getMainLooper())

    /** 可调参数，来自 [MikoSettings]。 */
    private var threshold = MikoSettings.DEFAULT_THRESHOLD
    private var debounceMillis = MikoSettings.DEFAULT_DEBOUNCE_MILLIS
    private var isReversed = false
    private var screenMode = ScreenMode.AUTO

    /** 上一次判定出的方向，用于检测旋转变化。 */
    private var lastOrientation: Orientation? = null

    /** 刚切换轴向：下一帧只建立基线，不触发。 */
    private var needsSettle = false

    /** 上一帧的原始倾斜值，用于判断"是否正在朝某方向动"。 */
    private var lastRawValue = 0f
    private var hasPreviousRaw = false

    /**
     * 是否"已武装"。
     * 触发一次后置为 false，必须回到接近水平（|倾斜| < 阈值的一半）才重新置位，
     * 防止在持续偏斜的状态下反复触发。
     */
    private var isArmed = true

    /** 冷却时长：切换方向或启动后，这段时间内完全不响应。 */
    private var cooldownMillis = COOLDOWN_MS

    private var lastTriggerTime = 0L

    // 滤波相关
    private var smoothedX = 0f
    private var isFirstSensorRead = true

    /** 最近一次收到传感器数据的时间。 */
    private var lastSensorEventAt = 0L

    private var sensorRegistered = false

    private val settingsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> readSettings() }

    /** 亮屏时重置传感器（部分 ROM 熄屏会停掉传感器上报）。 */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON) {
                Log.i(TAG, "屏幕点亮，重新注册传感器")
                registerSensor()
            }
        }
    }

    /** 心跳：只在传感器长时间无数据时重新注册，不做别的。 */
    private val heartbeat = object : Runnable {
        override fun run() {
            try {
                val silentFor = SystemClock.elapsedRealtime() - lastSensorEventAt
                if (silentFor > SENSOR_STALE_MS || !sensorRegistered) {
                    Log.w(TAG, "传感器 ${silentFor}ms 无数据，重新注册")
                    registerSensor()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "心跳异常", t)
            } finally {
                handler.postDelayed(this, HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        settings = MikoSettings.create(this)
        settings.prefs.registerOnSharedPreferenceChangeListener(settingsListener)
        readSettings()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

        // 1. 先起前台服务，保证后续步骤再慢也不会被系统当成后台服务杀掉
        runCatching { startForegroundCompat() }
            .onFailure { Log.e(TAG, "startForeground 失败", it) }

        // 2. 唤醒锁（失败不影响主功能）
        runCatching { acquireWakeLock() }
            .onFailure { Log.w(TAG, "唤醒锁申请失败", it) }

        // 3. 传感器
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) {
            Log.w(TAG, "设备没有加速度传感器，停止服务")
            stopSelf()
            return
        }
        accelerometer = sensor
        registerSensor()

        // 4. 屏幕监听（失败不影响主功能）
        runCatching {
            val filter = IntentFilter(Intent.ACTION_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(screenReceiver, filter)
            }
        }.onFailure { Log.w(TAG, "注册屏幕监听失败", it) }

        // 4.5 监听屏幕旋转：旋转时重置滤波，避免旧方向的平滑值造成误触发
        runCatching {
            displayManager.registerDisplayListener(
                object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) = Unit
                    override fun onDisplayRemoved(displayId: Int) = Unit
                    override fun onDisplayChanged(displayId: Int) {
                        if (displayId != Display.DEFAULT_DISPLAY) return
                        handler.post { onOrientationMayHaveChanged() }
                    }
                },
                handler,
            )
        }.onFailure { Log.w(TAG, "注册旋转监听失败", it) }

        lastOrientation = currentDisplayOrientation()

        // 5. 心跳
        lastSensorEventAt = SystemClock.elapsedRealtime()
        handler.postDelayed(heartbeat, HEARTBEAT_INTERVAL_MS)

        isRunning = true
        Log.i(TAG, "服务启动完成，传感器=${sensorRegistered}")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        readSettings()

        // 系统重建服务时，确保前台状态和传感器都在
        runCatching { keepForeground() }
            .onFailure { Log.w(TAG, "提升前台失败", it) }

        if (accelerometer != null && !sensorRegistered) {
            registerSensor()
        }

        handler.removeCallbacks(heartbeat)
        handler.postDelayed(heartbeat, HEARTBEAT_INTERVAL_MS)

        return START_STICKY
    }

    private fun readSettings() {
        threshold = settings.threshold
        debounceMillis = settings.debounceMillis
        isReversed = settings.isReversed
        screenMode = settings.screenMode
    }

    /** 注册加速度传感器。采样率用 GAME，保证响应足够灵敏。 */
    private fun registerSensor() {
        val sensor = accelerometer ?: return
        runCatching {
            if (sensorRegistered) {
                sensorManager.unregisterListener(this)
            }
            sensorRegistered = sensorManager.registerListener(
                this,
                sensor,
                SensorManager.SENSOR_DELAY_GAME,
            )
            isFirstSensorRead = true
            smoothedX = 0f
            // 首次读数只建基线，不触发（避免启动瞬间误切）
            needsSettle = true
            hasPreviousRaw = false
            isArmed = false
            // 启动也有冷却，防止刚开服务手机还歪着就触发
            lastTriggerTime = System.currentTimeMillis()
            cooldownMillis = STARTUP_COOLDOWN_MS
            lastSensorEventAt = SystemClock.elapsedRealtime()
        }.onFailure { Log.e(TAG, "注册传感器失败", it) }
    }

    /** 部分唤醒锁：熄屏后 CPU 不休眠，传感器才能持续上报。 */
    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG::tilt").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = CHANNEL_DESC
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("音乐倾斜控制服务运行中")
            .setContentText("左右倾斜手机切换歌曲")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    /** 提升为前台服务。 */
    private fun startForegroundCompat() {
        createAndActivateMediaSession()
        keepForeground()
    }

    private fun keepForeground() {
        createNotificationChannel()
        val notification = buildNotification()
        val type =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, type)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createAndActivateMediaSession() {
        val session = mediaSession ?: MediaSession(this, MEDIA_SESSION_TAG).also {
            mediaSession = it
        }
        session.isActive = true
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        lastSensorEventAt = SystemClock.elapsedRealtime()

        val raw = pickTiltValue(event)

        // 用原始值的相邻帧差值判断"是否在朝某方向动"。
        // 不能用平滑值的差值：平滑会把变化量压得很小，正常倾斜也可能判定失败。
        val rawDelta = if (hasPreviousRaw) raw - lastRawValue else 0f
        lastRawValue = raw
        hasPreviousRaw = true

        smoothedX = if (isFirstSensorRead) {
            isFirstSensorRead = false
            raw
        } else {
            FILTER_ALPHA * raw + (1 - FILTER_ALPHA) * smoothedX
        }

        val currentTime = System.currentTimeMillis()

        // 冷却期（切换方向 / 启动后的一段安静时间）内完全不做判断
        if (currentTime - lastTriggerTime < cooldownMillis) {
            // 冷却期间如果已经回正，说明手持姿态稳定了，重新武装
            if (abs(smoothedX) < threshold * REARM_RATIO) {
                isArmed = true
            }
            return
        }
        // 冷却结束，恢复成用户设置的防抖间隔
        if (cooldownMillis != debounceMillis) {
            cooldownMillis = debounceMillis
        }

        // 刚切换轴向后的第一帧只用来建立基线，不参与触发判断
        if (needsSettle) {
            needsSettle = false
            return
        }

        if (currentTime - lastTriggerTime < debounceMillis) return

        val direction = when {
            smoothedX > threshold -> NEXT
            smoothedX < -threshold -> PREVIOUS
            else -> {
                // 回到中位附近，允许下一次触发
                if (abs(smoothedX) < threshold * REARM_RATIO) isArmed = true
                return
            }
        }

        // 必须"重新武装"过才能触发：
        // 触发一次后，手机必须回到接近水平的位置才允许下一次，
        // 避免游戏时手腕持续偏着某个角度被反复判定为倾斜。
        if (!isArmed) return

        // 必须确实在往这个方向"动"才算有效倾斜：
        // 只看绝对值的话，手机慢慢滑到某个角度也会触发，横屏打游戏时手腕转动就容易误触。
        if (rawDelta * direction <= 0f) return

        lastTriggerTime = currentTime
        isArmed = false
        sendMediaKey(keyCodeFor(if (isReversed) -direction else direction))
    }

    /**
     * 从加速度数据里取出表示"物理左右倾斜"的那个分量。
     *
     * 加速度传感器的坐标系固定以手机自然方向为准，不随屏幕旋转。
     * 所以横屏打游戏时，物理上的左右歪对应的是 **Y 轴**，而不是 X 轴。
     *
     * 这里按**物理方向**判定（手机往哪边歪就是哪边），
     * 因此横屏左转还是右转都用同一个 Y 轴、同一个符号——不需要区分 90°/270°。
     */
    private fun pickTiltValue(event: SensorEvent): Float =
        tiltValueFor(
            values = event.values,
            landscape = effectiveOrientation() == Orientation.LANDSCAPE,
        )

    /**
     * 当前实际使用的方向。
     * 自动模式下读系统显示旋转；读不到时按竖屏处理。
     */
    private fun effectiveOrientation(): Orientation = when (screenMode) {
        ScreenMode.PORTRAIT -> Orientation.PORTRAIT
        ScreenMode.LANDSCAPE -> Orientation.LANDSCAPE
        ScreenMode.AUTO -> currentDisplayOrientation()
    }

    /** 读系统显示旋转，判断当前是横屏还是竖屏。 */
    private fun currentDisplayOrientation(): Orientation {
        return runCatching {
            val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            when (display.rotation) {
                Surface.ROTATION_90, Surface.ROTATION_270 -> Orientation.LANDSCAPE
                else -> Orientation.PORTRAIT
            }
        }.getOrElse { Orientation.PORTRAIT }
    }

    /**
     * 屏幕方向可能变了（旋转事件或设置变化后调用）。
     *
     * 轴切换的瞬间必须重置滤波器：原先平滑的 X 轴数据对新用的 Y 轴毫无意义。
     *
     * **但绝对不能把 lastTriggerTime 清零**：
     * 清零后防抖立刻失效，转屏动作本身带来的较大加速度会冲过阈值，
     * 误触发一次媒体按键（表现为音乐突然暂停/切歌）。
     * 正确做法是反过来——把时间戳设成"现在"，给自己一段冷静期。
     */
    private fun onOrientationMayHaveChanged() {
        val now = effectiveOrientation()
        if (now != lastOrientation) {
            Log.i(TAG, "方向变化: $lastOrientation -> $now，重置滤波并进入冷却")
            lastOrientation = now

            // 重置平滑值：下一帧直接采信原始读数，避免新旧轴数据混合
            isFirstSensorRead = true
            smoothedX = 0f
            needsSettle = true
            hasPreviousRaw = false
            isArmed = false

            // 冷却期加长到 3 秒：打游戏转屏时，游戏加载阶段手机常被晃动，
            // 冷却太短会在启动瞬间误发媒体键（表现为音乐暂停/切歌）。
            lastTriggerTime = System.currentTimeMillis()
            cooldownMillis = COOLDOWN_MS
        }
    }

    /** 倾斜检测使用的方向。 */
    private enum class Orientation { PORTRAIT, LANDSCAPE }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun sendMediaKey(keyCode: Int) {
        runCatching {
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            // 给播放器一点时间处理 DOWN 事件；同一帧连发 DOWN+UP 时，
            // 部分播放器会把一次按键解析成两次，或被吞掉。
            handler.postDelayed({
                runCatching {
                    audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                }.onFailure { Log.w(TAG, "派发 UP 失败", it) }
            }, KEY_UP_DELAY_MS)
        }.onFailure { Log.w(TAG, "派发媒体按键失败", it) }
    }

    override fun onDestroy() {
        Log.i(TAG, "服务销毁")
        isRunning = false
        handler.removeCallbacks(heartbeat)

        runCatching { unregisterReceiver(screenReceiver) }

        if (::settings.isInitialized) {
            settings.prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        }
        if (::sensorManager.isInitialized) {
            sensorManager.unregisterListener(this)
            sensorRegistered = false
        }
        mediaSession?.let { session ->
            runCatching {
                session.isActive = false
                session.release()
            }
        }
        mediaSession = null

        wakeLock?.let { lock ->
            runCatching { if (lock.isHeld) lock.release() }
        }
        wakeLock = null

        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "MusicControlService"
        private const val CHANNEL_ID = "music_control_channel"
        private const val CHANNEL_NAME = "音乐倾斜控制服务"
        private const val CHANNEL_DESC = "左右倾斜切换音乐的前台服务（通知栏常驻）"
        private const val NOTIFICATION_ID = 1001
        private const val MEDIA_SESSION_TAG = "MusicControlService"

        private const val FILTER_ALPHA = 0.15f

        /** DOWN 与 UP 之间的间隔，避免播放器把一次按键解析成异常状态。 */
        private const val KEY_UP_DELAY_MS = 40L

        /**
         * 切换方向（含横竖屏切换）后的冷却时长。
         * 打游戏时转屏 + 加载往往要好几秒，冷却太短会在游戏启动阶段误触发。
         */
        private const val COOLDOWN_MS = 3_000L

        /** 服务刚启动时的冷却时长，比正常切换更保守。 */
        private const val STARTUP_COOLDOWN_MS = 2_000L

        /** 回到阈值多少比例以内算"回正"，可以重新武装。 */
        private const val REARM_RATIO = 0.5f

        /** 心跳间隔 60 秒。 */
        private const val HEARTBEAT_INTERVAL_MS = 60_000L

        /** 超过 2 分钟没收到传感器数据，认为卡住，重新注册。 */
        private const val SENSOR_STALE_MS = 120_000L

        private const val NEXT = 1
        private const val PREVIOUS = -1

        private fun keyCodeFor(direction: Int): Int =
            if (direction == NEXT) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS

        @Volatile
        var isRunning: Boolean = false
            private set
    }
}

/**
 * 从加速度三轴读数里取出"物理左右"分量。
 *
 * 竖屏取 X 轴，横屏取 Y 轴（按物理方向判定，左转右转都一样）。
 * 抽成顶层函数是为了方便单元测试。
 */
fun tiltValueFor(values: FloatArray, landscape: Boolean): Float =
    if (landscape) values[1] else values[0]
