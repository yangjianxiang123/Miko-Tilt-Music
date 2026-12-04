package com.miracles.miko

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * 开机自启：如果用户上次开着服务，开机后自动把它恢复起来。
 *
 * 不做成"总是自启"，只有用户主动开过服务才恢复，避免开机后台偷跑。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }

        val settings = MikoSettings.create(context)
        if (!settings.wasServiceRunning || !settings.keepAliveOnTaskRemoved) {
            Log.i(TAG, "用户未开启服务或已关闭保活，跳过自启")
            return
        }

        runCatching {
            // Android 12+ 后台启动前台服务受限，开机广播有短暂豁免窗口
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, MusicControlService::class.java),
                )
            } else {
                context.startService(Intent(context, MusicControlService::class.java))
            }
            Log.i(TAG, "开机自启服务成功")
        }.onFailure { Log.w(TAG, "开机自启服务失败", it) }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
