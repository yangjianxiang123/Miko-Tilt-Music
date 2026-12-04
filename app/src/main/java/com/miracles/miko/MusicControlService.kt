package com.miracles.miko

import android.app.AlarmManager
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
 * 采用 mediaPlayback 前台服务类型（Android 14+ 强制要求前台服务必须声明类型），
 * 并创建 MediaSession 以满足 Android 15+ 对 mediaPlayback 类型需有活跃媒体会话的要求。
 *
 * ## 关于"运行一段时间后没反应"
 *
 * 长时间放置后会失效，通常是下面几个原因叠加，这里都做了处理：
 * 1. **传感器被系统降频或注销**：习惯性用 SENSOR_DELAY_GAME 在静止时会进入省电模式，
 *    部分 ROM 干脆停止上报。这里改用 SENSOR_DELAY_NORMAL + 心跳检测，
 *    发现长时间收不到数据就主动重新注册。
 * 2. **MediaSession 失去活跃态**：Android 15+ 要求 mediaPlayback 类型的前台服务
 *    必须有活跃会话，长时间无媒体活动会被系统置为非活跃。心跳里会重新激活。
 * 3. **进程被系统冻结（doze / 厂商省电）**：进入 doze 会暂停传感器。这里申请
 *    部分唤醒锁并忽略电池优化提示，配合心跳自愈。
 * 4. **任务被划掉**：onTaskRemoved 里重新拉起服务（部分 ROM 会连带杀进程，见下面的兜底）。
 */
class MusicControlService : Service(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private lateinit var audioManager: AudioManager
    private lateinit var settings: MikoSettings
    private lateinit var wakeLock: PowerManager.WakeLock
    private var accelerometer: Sensor? = null
    private var mediaSession: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())

    /** 本服务自己持有的传感器，避免使用界面注册的 SensorEventListener。 */
    private var threshold = MikoSettings.DEFAULT_THRESHOLD
    private var debounceMillis = MikoSettings.DEFAULT_DEBOUNCE_MILLIS
    private var isReversed = false

    private var lastTriggerTime = 0L

    // 滤波相关
    private var smoothedX = 0f
    private var isFirstSensorRead = true

    /** 最近一次收到传感器数据的时间（用 elapsedRealtime，不受系统改时间影响）。 */
    private var lastSensorEventAt = 0L

    /** 传感器当前是否已注册。 */
    private var sensorRegistered = false

    private val settingsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> readSettings() }

    /**
     * 屏幕亮灭监听：
     * 屏幕熄灭后部分 ROM 会停掉传感器，亮屏时重新注册一次能立刻恢复。
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    Log.i(TAG, "屏幕点亮，重置传感器")
                    restartSensor("screen_on")
                }

                Intent.ACTION_SCREEN_OFF -> {
                    // 熄屏后允许传感器重新开始，但不要注销：熄屏恰恰是主要使用场景
                    isFirstSensorRead = true
                }
            }
        }
    }

    /**
     * 心跳：每 [HEARTBEAT_INTERVAL_MS] 检查一次服务是否还"活着"，不活就自愈。
     * - 传感器长时间没数据 → 重新注册
     * - MediaSession 不活跃 → 重新激活
     * - 唤醒锁已释放 → 重新申请
     */
    private val heartbeat = object : Runnable {
        override fun run() {
            try {
                val silentFor = SystemClock.elapsedRealtime() - lastSensorEventAt
                if (silentFor > SENSOR_STALE_MS) {
                    Log.w(TAG, "传感器已 ${silentFor}ms 没有数据，重新注册")
                    restartSensor("stale")
                } else if (!sensorRegistered) {
                    restartSensor("not_registered")
                }

                // 重新激活媒体会话（Android 15+ 长时间无媒体活动会失效）
                runCatching {
                    mediaSession?.isActive = true
                }

                // 前台服务被杀后会变回普通服务，重新提权
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching { keepForeground() }
                }

                if (::wakeLock.isInitialized && !wakeLock.isHeld) {
                    runCatching { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "心跳执行异常", t)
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

        createNotificationChannel()
        startForegroundCompat()
        acquireWakeLock()

        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) {
            Log.w(TAG, "设备没有加速度传感器，停止服务")
            stopSelf()
            return
        }
        accelerometer = sensor
        registerSensor()

        // 监听屏幕开关
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(screenReceiver, filter)
        }

        // 启动心跳
        lastSensorEventAt = SystemClock.elapsedRealtime()
        handler.postDelayed(heartbeat, HEARTBEAT_INTERVAL_MS)

        isRunning = true
        Log.i(TAG, "服务启动完成")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        readSettings()

        // 从通知栏点"重启服务"、或系统重建服务时，确保传感器仍在工作
        if (!sensorRegistered) {
            restartSensor("start_command")
        }
        handler.removeCallbacks(heartbeat)
        handler.postDelayed(heartbeat, HEARTBEAT_INTERVAL_MS)

        // START_STICKY：被系统回收后也会尽量重建服务
        return START_STICKY
    }

    private fun readSettings() {
        threshold = settings.threshold
        debounceMillis = settings.debounceMillis
        isReversed = settings.isReversed
    }

    /** 注册加速度传感器。 */
    private fun registerSensor() {
        val sensor = accelerometer ?: return
        if (sensorRegistered) {
            sensorManager.unregisterListener(this)
        }
        // 用 NORMAL 采样率：GAME 在静止时会被系统降频甚至停掉，
        // 而倾斜识别本身不需要高频数据。
        val ok = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        sensorRegistered = ok
        isFirstSensorRead = true
        lastSensorEventAt = SystemClock.elapsedRealtime()
        Log.i(TAG, "注册传感器: $ok")
    }

    /** 重新注册传感器（心跳 / 亮屏 / 启动命令都会调用）。 */
    private fun restartSensor(reason: String) {
        Log.i(TAG, "重置传感器，原因: $reason")
        registerSensor()
    }

    /**
     * 部分唤醒锁：保证 CPU 不休眠，传感器才能持续上报。
     * 用超时版本避免异常退出时永久持锁。
     */
    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG::tilt")
            wakeLock.setReferenceCounted(false)
            wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
        }.onFailure { Log.w(TAG, "获取唤醒锁失败", it) }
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

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // 通知栏上的"重启服务"按钮：传感器万一还是卡住，可以一键重置
        val restartIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MusicControlService::class.java).setAction(ACTION_RESTART),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("音乐倾斜控制服务运行中")
            .setContentText("左右倾斜手机切换歌曲")
            .setContentIntent(contentIntent)
            .setOngoing(true) // 常驻通知，不可被用户滑动清除
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "重启服务", restartIntent)
            .build()
    }

    /**
     * 启动为前台服务，通知栏常驻。mediaPlayback 类型需有活跃的 MediaSession。
     */
    private fun startForegroundCompat() {
        // 激活媒体会话（Android 15+ mediaPlayback 类型的前台服务必须有活跃会话）
        createAndActivateMediaSession()
        keepForeground()
    }

    /** 把服务提升为前台（心跳也会调用，防止被降级）。 */
    private fun keepForeground() {
        val notification = buildNotification()
        val foregroundServiceType =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }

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

    /**
     * 用户从最近任务里划掉应用时：重启自己。
     * 部分 ROM 会连进程一起杀，这时靠 AlarmManager 兜底拉起。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "任务被移除，尝试保持服务")
        if (!settings.keepAliveOnTaskRemoved) {
            super.onTaskRemoved(rootIntent)
            return
        }

        runCatching {
            val restart = PendingIntent.getService(
                this,
                2,
                Intent(this, MusicControlService::class.java).setAction(ACTION_RESTART),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
            // setExactAndAllowWhileIdle 在 doze 下也能触发
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + TASK_REMOVED_RESTART_DELAY_MS,
                    restart,
                )
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + TASK_REMOVED_RESTART_DELAY_MS, restart)
            }
        }.onFailure { Log.w(TAG, "设置重启闹钟失败", it) }

        super.onTaskRemoved(rootIntent)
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

        if (::wakeLock.isInitialized) {
            runCatching { if (wakeLock.isHeld) wakeLock.release() }
        }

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

        /** 通知栏"重启服务"按钮的 action。 */
        const val ACTION_RESTART = "com.miracles.miko.action.RESTART_SERVICE"

        private const val FILTER_ALPHA = 0.15f

        /** 心跳间隔：30 秒检查一次是否还活着。 */
        private const val HEARTBEAT_INTERVAL_MS = 30_000L

        /** 超过这个时间没收到传感器数据，就认为卡住了，重新注册（约 3 个心跳周期）。 */
        private const val SENSOR_STALE_MS = 100_000L

        /** 唤醒锁：30 分钟超时，心跳会续期。 */
        private const val WAKE_LOCK_TIMEOUT_MS = 30 * 60_000L

        /** 任务被划掉后多久尝试重启。 */
        private const val TASK_REMOVED_RESTART_DELAY_MS = 2_000L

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
