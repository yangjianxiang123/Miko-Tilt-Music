package com.miracles.miko

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * 电池优化豁免（"后台无限制运行"）的状态查询与申请。
 *
 * 国产 ROM（小米 HyperOS、华为 EMUI、OPPO ColorOS 等）对后台应用限制很严格：
 * 即使开了前台服务，长时间在后台也可能被冻结，传感器停止上报。
 * 申请加入电池优化白名单是最通用的解法。
 *
 * 注意：这些跳转目标都是厂商/系统私有的，找不到时会降级为应用详情页。
 */
object BatteryOptimization {

    private const val TAG = "BatteryOptimization"

    /**
     * 当前是否已经豁免（不受电池优化限制）。
     *
     * Android 6 以下没有这项机制，直接视为已豁免。
     */
    fun isIgnoring(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * 申请豁免。
     *
     * 优先弹出系统的「是否允许忽略电池优化」对话框（需要
     * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 权限）；
     * 部分 ROM 没有这个对话框，就退回到电池优化设置列表。
     *
     * @return true 表示成功打开了某个设置页
     */
    @SuppressLint("BatteryLife")
    fun request(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false

        // 1. 系统对话框（最直接）
        val requestIntent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (startSafely(context, requestIntent)) return true

        // 2. 电池优化设置列表
        val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (startSafely(context, listIntent)) return true

        // 3. 应用详情页（兜底）
        return openAppDetails(context)
    }

    /** 打开本应用的详情页（用户可在这里开自启动、调整权限）。 */
    fun openAppDetails(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafely(context, intent)
    }

    private fun startSafely(context: Context, intent: Intent): Boolean =
        runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            Log.w(TAG, "无法打开设置页: ${intent.action}", it)
            false
        }

    /** 当前 ROM 是否是小米 / 红米（HyperOS、MIUI）。 */
    fun isXiaomi(): Boolean {
        val brand = Build.BRAND?.lowercase().orEmpty()
        val manufacturer = Build.MANUFACTURER?.lowercase().orEmpty()
        return brand.contains("xiaomi") || brand.contains("redmi") ||
            manufacturer.contains("xiaomi")
    }

    /** 当前 ROM 是否是华为 / 荣耀。 */
    fun isHuawei(): Boolean {
        val brand = Build.BRAND?.lowercase().orEmpty()
        val manufacturer = Build.MANUFACTURER?.lowercase().orEmpty()
        return brand.contains("huawei") || brand.contains("honor") ||
            manufacturer.contains("huawei") || manufacturer.contains("honor")
    }
}
