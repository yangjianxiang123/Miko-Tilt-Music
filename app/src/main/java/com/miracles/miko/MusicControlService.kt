package com.miracles.miko

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioManager
import android.media.session.MediaSession
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat

/**
 * 前台服务：通知栏常驻保活，后台持续监听加速度传感器，左右倾斜切换音乐。
 * 采用 mediaPlayback 前台服务类型（Android 14+ 强制要求前台服务必须声明类型），
 * 并创建 MediaSession 以满足 Android 15+ 对 mediaPlayback 类型需有活跃媒体会话的要求。
 *
 * 可调参数来自 [MikoSettings]（SharedPreferences），界面改动通过内容观察者实时同步到本服务。
 */
class MusicControlService : Service(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private lateinit var audioManager: AudioManager
    private lateinit var settings: MikoSettings
    private var accelerometer: Sensor? = null
    private var mediaSession: MediaSession? = null

    /** 本服务自己持有的传感器，避免使用界面注册的 SensorEventListener。 */
    private var threshold = MikoSettings.DEFAULT_THRESHOLD
    private var debounceMillis = MikoSettings.DEFAULT_DEBOUNCE_MILLIS
    private var isReversed = false

    private var lastTriggerTime = 0L

    // 滤波相关
    private var smoothedX = 0f
    private var isFirstSensorRead = true

    private val settingsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> readSettings() }

    override fun onCreate() {
        super.onCreate()
        settings = MikoSettings.create(this)
        settings.prefs.registerOnSharedPreferenceChangeListener(settingsListener)
        readSettings()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        createNotificationChannel()
        startForegroundCompat()

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) {
            Log.w(TAG, "设备没有加速度传感器，停止服务")
            stopSelf()
            return
        }
        accelerometer = sensor
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        isRunning = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        readSettings()
        // START_STICKY：即使被系统回收，也会尽量重建服务（配合前台服务实现保活）
        return START_STICKY
    }

    private fun readSettings() {
        threshold = settings.threshold
        debounceMillis = settings.debounceMillis
        isReversed = settings.isReversed
    }

    /** 创建通知渠道（Android 8.0+ 必须）。 */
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

    /**
     * 启动为前台服务，通知栏常驻。mediaPlayback 类型需有活跃的 MediaSession。
     */
    private fun startForegroundCompat() {
        // 激活媒体会话（Android 15+ mediaPlayback 类型的前台服务必须有活跃会话）
        createAndActivateMediaSession()

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("音乐倾斜控制服务运行中")
            .setContentText("左右倾斜手机切换歌曲")
            .setContentIntent(contentIntent)
            .setOngoing(true) // 常驻通知，不可被用户滑动清除
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

        val foregroundServiceType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Android 13+ 前台服务必须指定类型，且类型需在 manifest 中声明
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }

        // 调用 platform 的 startForeground：
        // API 29+ 三参数版本可同时声明前台服务类型，与 manifest 中声明保持一致。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, foregroundServiceType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /** 创建并激活 MediaSession，满足 Android 15+ 对 mediaPlayback 前台服务的要求。 */
    private fun createAndActivateMediaSession() {
        val session = mediaSession ?: MediaSession(this, MEDIA_SESSION_TAG).also {
            mediaSession = it
        }
        session.isActive = true
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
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
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    override fun onDestroy() {
        isRunning = false
        if (::settings.isInitialized) {
            settings.prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        }
        if (::sensorManager.isInitialized) {
            sensorManager.unregisterListener(this)
        }
        mediaSession?.let { session ->
            session.isActive = false
            session.release()
        }
        mediaSession = null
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

        /** 右倾触发"下一曲"，左倾触发"上一曲"；交换方向时取反。 */
        private const val NEXT = 1
        private const val PREVIOUS = -1

        private fun keyCodeFor(direction: Int): Int =
            if (direction == NEXT) KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PREVIOUS

        /** 服务是否在运行（供 Activity 查询状态）。 */
        @Volatile
        var isRunning: Boolean = false
            private set
    }
}
