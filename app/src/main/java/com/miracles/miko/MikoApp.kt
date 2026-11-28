package com.miracles.miko

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 应用入口：在进程启动时就把当前背景预处理好。
 *
 * 这样打开应用时 Compose 的首帧就能拿到用户选的图片，
 * 不会先闪一下默认壁纸再切换过去；同时把配色种子算好并写入缓存。
 */
class MikoApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()

        appScope.launch {
            runCatching {
                val settings = MikoSettings.create(this@MikoApp)
                val choice = settings.backgroundChoice
                val selection = BackgroundSelection.parse(choice)

                if (selection is BackgroundSelection.Custom) {
                    // 只预热用到的这张，避免无谓地解码
                    Backgrounds.preload(this@MikoApp, selection.uri)
                }

                // 已有这张壁纸的缓存就不重复取色
                if (settings.cachedPaletteFor(choice) != null) {
                    return@runCatching
                }
                val seed = when (selection) {
                    is BackgroundSelection.BuiltIn ->
                        builtInPalette(this@MikoApp, selection.background).first

                    is BackgroundSelection.Custom ->
                        Backgrounds.palettePixels(this@MikoApp, selection.uri)
                            ?.first
                            ?.let(PaletteGenerator::seedFrom)
                }
                if (seed != null) {
                    settings.putCachedPalette(choice, seed)
                }
            }
        }
    }
}
