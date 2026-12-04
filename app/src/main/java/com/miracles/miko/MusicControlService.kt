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
import android.media.AudioManager
import android.media.session.MediaSession
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat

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
    private var accelerometer: Sensor? = null
    private var mediaSession: MediaSession? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val handler = Handler(Looper.getMainLooper())

    /** 可调参数，来自 [MikoSettings]。 */
    private var threshold = MikoSettings.DEFAULT_THRESHOLD
    private var debounceMillis = MikoSettings.DEFAULT_DEBOUNCE_MILLIS
    private var isReversed = false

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

        val rawX = event.values[0]

        smoothedX = if (isFirstSensorRead) {
            isFirstSensorRead = false
            rawX
        } else {
            FILTER_ALPHA * rawX + (1 - FILTER_ALPHA) * smoothedX
        }

        val currentTime = System.currentTimeMillis()
        if (currentTime - lastTriggerTime < debounceMillis) return

        val direction = when {
            smoothedX > threshold -> NEXT
            smoothedX < -threshold -> PREVIOUS
            else -> return
        }
        lastTriggerTime = currentTime
        sendMediaKey(keyCodeFor(if (isReversed) -direction else direction))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun sendMediaKey(keyCode: Int) {
        runCatching {
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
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
