package com.miracles.miko

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 背景图片读取工具。
 */
object Backgrounds {

    /**
     * 已解码背景图的缓存（按 uri 索引）。
     *
     * 启动时由 [MikoApp] 预热：这样 Compose 首帧就能拿到图片，不会先闪一下默认樱花图。
     */
    private val decodedCache = HashMap<String, ImageBitmap>()

    /** 主线程可用：取已缓存的背景图，没有返回 null。 */
    fun cached(uriString: String): ImageBitmap? = synchronized(decodedCache) {
        decodedCache[uriString]
    }

    /**
     * 预热缓存：把当前背景解码好放进内存。
     * 应在 Application.onCreate 里调用（后台线程），不阻塞界面。
     */
    suspend fun preload(context: Context, uriString: String): ImageBitmap? {
        synchronized(decodedCache) { decodedCache[uriString] }?.let { return it }

        val bitmap = loadBitmap(context, uriString, 1080) ?: return null
        synchronized(decodedCache) { decodedCache[uriString] = bitmap }
        return bitmap
    }

    /** 清除全部缓存（换图后可调用，避免占内存）。 */
    fun clearCache() = synchronized(decodedCache) { decodedCache.clear() }

    /**
     * 读取 content:// uri 对应的图片，并按目标宽度做降采样，
     * 避免用户选了 6000px 的照片时直接把内存撑爆。
     */
    suspend fun loadBitmap(context: Context, uriString: String, targetWidthPx: Int): ImageBitmap? =
        withContext(Dispatchers.IO) {
            runCatching {
                decodeSampled(context, uriString, targetWidthPx)?.asImageBitmap()
            }.getOrNull()
        }

    /**
     * 计算图片平均亮度（0f ~ 1f）。
     * 用来判断用户选的背景是偏亮还是偏暗，从而自动决定遮罩方向。
     */
    suspend fun averageLuminance(context: Context, uriString: String): Float? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bitmap = decodeSampled(context, uriString, 96) ?: return@runCatching null
                val w = bitmap.width
                val h = bitmap.height
                if (w <= 0 || h <= 0) return@runCatching null

                var total = 0.0
                var count = 0
                val stepX = (w / 24).coerceAtLeast(1)
                val stepY = (h / 24).coerceAtLeast(1)
                var y = 0
                while (y < h) {
                    var x = 0
                    while (x < w) {
                        val pixel = bitmap.getPixel(x, y)
                        val r = (pixel shr 16) and 0xFF
                        val g = (pixel shr 8) and 0xFF
                        val b = pixel and 0xFF
                        // 感知亮度（Rec. 709）
                        total += 0.2126 * r + 0.7152 * g + 0.0722 * b
                        count++
                        x += stepX
                    }
                    y += stepY
                }
                bitmap.recycle()
                if (count == 0) null else (total / count / 255.0).toFloat()
            }.getOrNull()
        }

    private fun decodeSampled(context: Context, uriString: String, targetWidthPx: Int): Bitmap? {
        val uri = Uri.parse(uriString)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetWidthPx.coerceAtLeast(1)) {
            sample *= 2
        }
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOptions)
        }
    }

    /**
     * 一张缩到很小的缩略图（约 48px 宽），用于同时计算亮度与取色，
     * 避免为了算配色再把大图解码一遍。
     */
    suspend fun palettePixels(context: Context, uriString: String): Pair<IntArray, Float>? =
        withContext(Dispatchers.IO) {
            runCatching {
                val bitmap = decodeSampled(context, uriString, 48) ?: return@runCatching null
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                bitmap.recycle()

                var total = 0.0
                for (pixel in pixels) {
                    val r = (pixel shr 16) and 0xFF
                    val g = (pixel shr 8) and 0xFF
                    val b = pixel and 0xFF
                    total += 0.2126 * r + 0.7152 * g + 0.0722 * b
                }
                val luminance =
                    if (pixels.isEmpty()) 0.5f else (total / pixels.size / 255.0).toFloat()
                pixels to luminance
            }.getOrNull()
        }
}

/**
 * 从内置背景图里取色。
 *
 * @return 种子色与平均亮度；纯色渐变背景返回固定的一套手调值。
 */
suspend fun builtInPalette(
    context: Context,
    background: BuiltInBackground,
): Pair<PaletteGenerator.Seed, Float> = withContext(Dispatchers.IO) {
    if (background.isGradient) {
        // 纯色背景：直接用固定种子色，不等取色、也不受旧缓存影响
        return@withContext BuiltInBackground.SOLID_SEED to 0.78f
    }

    runCatching {
        val bitmap = BitmapFactory.decodeResource(context.resources, background.resId)
        val scaled = Bitmap.createScaledBitmap(bitmap, 48, 85, true)
        val pixels = IntArray(scaled.width * scaled.height)
        scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        scaled.recycle()
        bitmap.recycle()

        var total = 0.0
        for (pixel in pixels) {
            total += 0.2126 * ((pixel shr 16) and 0xFF) +
                0.7152 * ((pixel shr 8) and 0xFF) +
                0.0722 * (pixel and 0xFF)
        }
        val luminance = (total / pixels.size / 255.0).toFloat()
        (PaletteGenerator.seedFrom(pixels) ?: PaletteGenerator.Seed(320f, 0.45f)) to luminance
    }.getOrElse { PaletteGenerator.Seed(320f, 0.45f) to 0.72f }
}

/**
 * 玻璃质感卡片。
 *
 * 不做背景模糊：壁纸保持清晰，玻璃感来自材质本身——
 * 1. 半透明玻璃底色（白/暗紫），背后的壁纸透上来并带上玻璃的颜色；
 * 2. 1dp 白色描边模拟玻璃边缘的高光反射；
 * 3. 内侧再叠一层极淡的高光渐变，模拟玻璃表面的反光。
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(22.dp),
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = isSystemInDarkTheme()

    // 玻璃底色：略透，让壁纸的颜色渗上来
    val tint = if (isDark) {
        colors.surface.copy(alpha = 0.66f)
    } else {
        Color.White.copy(alpha = 0.46f)
    }
    // 玻璃边缘高光
    val rim = if (isDark) {
        colors.onSurface.copy(alpha = 0.20f)
    } else {
        Color.White.copy(alpha = 0.92f)
    }
    // 玻璃表面的自左上到右下的淡淡反光
    val sheen = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.07f), Color.Transparent)
        } else {
            listOf(Color.White.copy(alpha = 0.30f), Color.Transparent)
        },
    )

    Column(
        modifier = modifier
            .clip(shape)
            .background(tint)
            .background(sheen)
            .border(BorderStroke(1.dp, rim), shape),
        content = content,
    )
}

/**
 * 整个界面的背景：内置图 / 自定义图 + 雾面遮罩。
 *
 * 壁纸本身保持清晰；卡片通过 [GlassCard] 对自身背后的区域做局部模糊，
 * 从而形成"盖在照片上的磨砂玻璃"质感。
 */
@Composable
fun AppBackground(
    selection: BackgroundSelection,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val isDark = isSystemInDarkTheme()
    val context = LocalContext.current

    // 背景的"种子色 + 平均亮度"：既用来决定遮罩方向，也用来生成整站配色。
    val palette by produceState<Pair<PaletteGenerator.Seed, Float>?>(null, selection) {
        value = when (selection) {
            is BackgroundSelection.BuiltIn -> builtInPalette(context, selection.background)
            is BackgroundSelection.Custom -> Backgrounds.palettePixels(context, selection.uri)
                ?.let { (pixels, luminance) ->
                    (PaletteGenerator.seedFrom(pixels) ?: PaletteGenerator.Seed(310f, 0.45f)) to luminance
                }
        }
    }

    val luminance = palette?.second
    val customIsDark = luminance != null && luminance < 0.35f
    val customIsLight = luminance != null && luminance > 0.75f

    // 雾面遮罩：卡片自己会磨砂，这里只负责整体明暗与文字对比，尽量别盖住壁纸
    val haze = when {
        customIsDark && !isDark -> Brush.verticalGradient(
            listOf(Color(0x73FFFFFF), Color(0xA6FFFFFF), Color(0xBBFFFFFF)),
        )

        customIsLight && isDark -> Brush.verticalGradient(
            listOf(Color(0x66120C18), Color(0x99120C18), Color(0xB3120C18)),
        )

        isDark -> Brush.verticalGradient(
            listOf(Color(0x4D0C0812), Color(0x800C0812), Color(0x990C0812)),
        )

        else -> Brush.verticalGradient(
            listOf(Color(0x14FFFFFF), Color(0x33FFFFFF), Color(0x4DFFFFFF)),
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 壁纸层：保持清晰
        Box(modifier = Modifier.fillMaxSize()) {
            when (selection) {
                is BackgroundSelection.BuiltIn -> BuiltInBackdrop(
                    background = selection.background,
                    isDark = isDark,
                )

                is BackgroundSelection.Custom -> CustomBackgroundImage(uri = selection.uri)
            }
        }

        // 雾面层
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(haze),
        )

        content()
    }
}

/**
 * 背景 + 主题的联合容器：先从背景里取色，再把这套配色交给 [MikoTheme]。
 *
 * 这样"配色跟着壁纸走"在整站生效：按钮、开关、卡片底色都会带上壁纸的主色调。
 *
 * 配色按背景分别缓存：同一张壁纸只取色一次。
 * 冷启动和"切换壁纸后返回主界面"都能在**首帧**命中缓存。
 */
@Composable
fun ThemedBackground(
    selection: BackgroundSelection,
    isDark: Boolean,
    cacheKey: String,
    cachedSeed: PaletteGenerator.Seed?,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val settings = remember { MikoSettings.create(context) }

    // 纯色背景用固定种子色，不走缓存：改了色值就立即生效，不会被旧缓存拖住
    val fixedSolidSeed = remember(selection) {
        (selection as? BackgroundSelection.BuiltIn)
            ?.background
            ?.takeIf { it.isGradient }
            ?.let { BuiltInBackground.SOLID_SEED }
    }

    // 直接按当前背景读缓存，不依赖外部传入的偶然值：
    // 切换壁纸时 cacheKey 一变，这里立刻就能拿到新壁纸已缓存的种子色。
    val seedForSelection = remember(selection) {
        fixedSolidSeed ?: cachedSeed ?: settings.cachedPaletteFor(cacheKey)
    }
    var seed by remember(selection) { mutableStateOf(seedForSelection) }

    LaunchedEffect(selection, cacheKey) {
        if (seedForSelection != null) {
            seed = seedForSelection
            // 纯色背景的种子是写死的、图片壁纸用的是缓存，都不需要再取色
            return@LaunchedEffect
        }
        // 这张壁纸第一次用：后台取色，算完写缓存
        val computed = when (selection) {
            is BackgroundSelection.BuiltIn ->
                builtInPalette(context, selection.background).first

            is BackgroundSelection.Custom ->
                Backgrounds.palettePixels(context, selection.uri)
                    ?.first
                    ?.let(PaletteGenerator::seedFrom)
        }
        if (computed != null) {
            settings.putCachedPalette(cacheKey, computed)
            seed = computed
        }
    }

    val activeSeed = seed
    val scheme = remember(activeSeed, isDark) {
        PaletteGenerator.colorScheme(activeSeed, isDark)
    }

    MikoTheme(darkTheme = isDark, colorScheme = scheme) {
        AppBackground(selection = selection) {
            content()
        }
    }
}

/**
 * 用户自选背景。解码完成前先用内置樱花图垫底，避免露出白色闪烁。
 */
@Composable
private fun CustomBackgroundImage(uri: String) {
    val context = LocalContext.current
    // 优先用启动时预热好的缓存，首帧就是用户选的图，不会闪一下樱花
    val bitmap by produceState<ImageBitmap?>(initialValue = Backgrounds.cached(uri), uri) {
        if (value == null) {
            value = Backgrounds.preload(context, uri)
        }
    }
    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Image(
            painter = painterResource(BuiltInBackground.DEFAULT.resId),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * 绘制一个内置背景：图片壁纸，或纯色渐变。
 */
@Composable
fun BuiltInBackdrop(background: BuiltInBackground, isDark: Boolean = isSystemInDarkTheme()) {
    if (background.isGradient) {
        // 纯色背景：浅色用指定色，深色压暗一档，避免亮色底配白字看不清
        val base = BuiltInBackground.SOLID_COLOR
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(if (isDark) base.copy(alpha = 1f).darken(0.62f) else base),
        )
    } else {
        Image(
            painter = painterResource(background.resId),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** 把颜色按比例压暗（[amount] 为 0~1 的黑度）。 */
private fun Color.darken(amount: Float): Color = Color(
    red = red * (1f - amount),
    green = green * (1f - amount),
    blue = blue * (1f - amount),
    alpha = alpha,
)

/**
 * 背景选择页的缩略图。
 */
@Composable
fun BackgroundThumbnail(selection: BackgroundSelection, modifier: Modifier = Modifier) {
    when (selection) {
        is BackgroundSelection.BuiltIn -> if (selection.background.isGradient) {
            Box(modifier = modifier.background(BuiltInBackground.SOLID_COLOR))
        } else {
            Image(
                painter = painterResource(selection.background.resId),
                contentDescription = selection.background.label,
                contentScale = ContentScale.Crop,
                modifier = modifier,
            )
        }

        is BackgroundSelection.Custom -> {
            val context = LocalContext.current
            val bitmap by produceState<ImageBitmap?>(initialValue = null, selection.uri) {
                value = Backgrounds.loadBitmap(context, selection.uri, 360)
            }
            val image = bitmap
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = "自定义背景",
                    contentScale = ContentScale.Crop,
                    modifier = modifier,
                )
            } else {
                Box(
                    modifier = modifier.background(
                        Brush.linearGradient(listOf(Color(0xFFEADCF3), Color(0xFFF7E3F1))),
                    ),
                )
            }
        }
    }
}

/**
 * 图片选择器：返回一个"打开相册"的 lambda。
 *
 * 用 OpenDocument 而不是 GetContent：只有 OpenDocument 的 uri 才能
 * takePersistableUriPermission，否则应用重启后就读不到用户选的图片了。
 */
@Composable
fun rememberImagePicker(onPicked: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            // 拿到持久读权限，重启后依然能读出这张图
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            onPicked(uri.toString())
        }
    }
    return remember(launcher) { { launcher.launch(arrayOf("image/*")) } }
}
