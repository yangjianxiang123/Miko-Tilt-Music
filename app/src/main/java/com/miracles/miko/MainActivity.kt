package com.miracles.miko

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.flow.MutableStateFlow

/** 底部署名跳转的目标地址。 */
const val AUTHOR_URL = "https://github.com/yangjianxiang123"

/**
 * 主界面：实时倾斜角度、灵敏度 / 防抖 / 方向调节、倾斜切歌服务的开关，
 * 底部是作者 GitHub 主页的链接。
 *
 * 界面状态放在 Activity 级 [UiState] 中（进程内单例），旋转屏幕不会丢失调节进度；
 * 设置本身持久化在 SharedPreferences，前台服务会通过内容观察者实时读取。
 */
class MainActivity : ComponentActivity() {

    private lateinit var settings: MikoSettings
    private lateinit var uiState: UiState
    private var tiltReader: TiltDisplayReader? = null
    private val serviceStatePoller =
        ServiceStatePoller(onState = { uiState.refreshServiceState() })

    /**
     * 当前背景选择，由主线程更新（背景选择页返回时刷新）。
     *
     * 初值直接取设置里的值，而不是先给一个默认背景：
     * 否则首帧会闪一下默认樱花图，再切成用户选的图片。
     */
    private lateinit var backgroundChoiceState: MutableStateFlow<String>

    /** Android 13+ 通知权限：无论用户是否允许，都继续申请电池优化豁免并启动服务。 */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            requestBatteryOptimizationThenStart()
        }

    override fun onStart() {
        super.onStart()
        // 兜底同步背景设置（背景页返回时也会通过 result 回调更早地同步一次）
        backgroundChoiceState.value = settings.backgroundChoice
    }

    /**
     * 从系统设置对话框返回时继续启动服务。
     *
     * 申请电池优化豁免会跳到系统页面，回来后 onResume 被调用；
     * 此时无论用户是否同意，都要把服务起来（不同意只是可能被系统限制，
     * 应用本身仍能工作）。
     */
    override fun onResume() {
        super.onResume()
        if (pendingServiceStart) {
            pendingServiceStart = false
            val ignoring = BatteryOptimization.isIgnoring(this)
            android.util.Log.i("MainActivity", "电池优化豁免: $ignoring")
            startMusicService()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        settings = MikoSettings.get(this)
        // 必须在 setContent 之前初始化，保证首帧就是正确的背景
        backgroundChoiceState = MutableStateFlow(settings.backgroundChoice)
        uiState = UiState(settings)
        val reader = TiltDisplayReader(
            context = this,
            onAngleChanged = { uiState.onTiltChanged(it) },
            onSensorUnavailable = { uiState.onSensorUnavailable() },
        )
        tiltReader = reader

        // 背景选择页返回时立刻同步背景选择，保证配色首帧正确
        val backgroundLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
        ) {
            backgroundChoiceState.value = settings.backgroundChoice
        }

        val openBackground = {
            backgroundLauncher.launch(Intent(this, BackgroundActivity::class.java))
            // 背景选择页从主界面右侧滑入
            @Suppress("DEPRECATION")
            overridePendingTransition(
                R.anim.slide_in_right,
                R.anim.fade_out_slight,
            )
        }

        setContent {
            // 深浅模式：默认浅色，点左上角按钮手动切换
            var manualMode by remember { mutableStateOf(settings.themeMode) }
            val darkTheme = manualMode == ThemeMode.DARK

            // 背景选择页返回后，prefs 里的值会变；这里用监听器触发重组
            val backgroundChoice by backgroundChoiceState.collectAsState()

            // 让系统状态栏图标跟着深浅模式走（不重建 Activity）
            val view = LocalView.current
            SideEffect {
                val window = (view.context as? Activity)?.window ?: return@SideEffect
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }

            // 用 LocalConfiguration 覆盖系统深色标志，让 Compose 内部的 isSystemInDarkTheme() 也跟随
            val configuration = LocalConfiguration.current
            val overridden = remember(configuration, darkTheme) {
                Configuration(configuration).apply {
                    if (darkTheme) {
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                            Configuration.UI_MODE_NIGHT_YES
                    } else {
                        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                            Configuration.UI_MODE_NIGHT_NO
                    }
                }
            }

            CompositionLocalProvider(LocalConfiguration provides overridden) {
                ThemedBackground(
                    selection = BackgroundSelection.parse(backgroundChoice),
                    isDark = darkTheme,
                    cacheKey = backgroundChoice,
                    // 每张壁纸各自缓存，切壁纸后返回也能首帧命中
                    cachedSeed = settings.cachedPaletteFor(backgroundChoice),
                ) {
                    MainScreen(
                        uiState = uiState,
                        isDarkTheme = darkTheme,
                        onToggleTheme = {
                            val next = (manualMode ?: ThemeMode.LIGHT).toggle()
                            manualMode = next
                            settings.themeMode = next
                        },
                        onThresholdChange = uiState::onThresholdProgressChanged,
                        onDebounceChange = uiState::onDebounceProgressChanged,
                        onReversedChange = uiState::onReversedChanged,
                        onScreenModeChange = uiState::onScreenModeChanged,
                        onStartService = ::requestBatteryOptimizationThenStart,
                        onStopService = ::stopMusicService,
                        onResetSettings = ::resetSettings,
                        onOpenAuthorPage = ::openAuthorPage,
                        onOpenBackgroundPicker = openBackground,
                    )
                }
            }
        }

        // 前后台切换时只注册 / 注销"显示用"传感器与状态轮询。
        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        backgroundChoiceState.value = settings.backgroundChoice
                        uiState.refreshServiceState()
                        if (!reader.start()) uiState.onSensorUnavailable()
                        serviceStatePoller.start()
                    }

                    Lifecycle.Event.ON_STOP -> {
                        reader.stop()
                        serviceStatePoller.stop()
                    }

                    else -> Unit
                }
            },
        )
    }

    override fun onDestroy() {
        serviceStatePoller.stop()
        tiltReader?.stop()
        super.onDestroy()
    }

    /**
     * 打开作者 GitHub 主页。手机上优先交给 GitHub App / 浏览器处理。
     */
    private fun openAuthorPage() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AUTHOR_URL))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        runCatching { startActivity(intent) }.onFailure {
            // 极少数设备没有可用浏览器时，至少不要让应用崩溃
            android.util.Log.w("MainActivity", "无法打开链接: $AUTHOR_URL", it)
        }
    }

    /**
     * Android 13+ 需要运行时申请通知权限，否则通知栏常驻通知不会显示。
     */
    private fun requestNotificationPermissionAndStart() {
        val needsPermission =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
        if (needsPermission) {
            pendingServiceStart = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        requestBatteryOptimizationThenStart()
    }

    /** 服务是否已经启动过（用于判断电池优化豁免后要不要接着启动）。 */
    private var pendingServiceStart = false

    /**
     * 开启服务前，先请求「忽略电池优化」。
     *
     * 国产 ROM（小米 HyperOS、华为 EMUI 等）限制很严，不开这个的话
     * 应用在后台会被冻结，倾斜切歌就失效了。
     * 申请是自动的：弹系统对话框，用户允许或拒绝后都会继续启动服务。
     */
    private fun requestBatteryOptimizationThenStart() {
        // 已经豁免，或系统版本太低不支持，直接启动
        if (BatteryOptimization.isIgnoring(this)) {
            startMusicService()
            return
        }

        pendingServiceStart = true
        val opened = BatteryOptimization.request(this)
        if (!opened) {
            // 连设置页都打不开（极少见），别卡住流程
            pendingServiceStart = false
            startMusicService()
        }
    }

    /** 开启前台服务：通知栏常驻保活，后台持续监听传感器。 */
    private fun startMusicService() {
        // 记下来，开机后可自动恢复（只有用户主动开过才恢复）
        settings.wasServiceRunning = true
        ContextCompat.startForegroundService(this, Intent(this, MusicControlService::class.java))
        uiState.refreshServiceState()
    }

    /** 停止前台服务。 */
    private fun stopMusicService() {
        settings.wasServiceRunning = false
        stopService(Intent(this, MusicControlService::class.java))
        uiState.refreshServiceState()
    }

    /** 恢复默认的灵敏度、防抖间隔与方向。 */
    private fun resetSettings() {
        settings.resetToDefaults()
        uiState.rereadSettings()
    }
}

/** 主界面（无状态，方便预览和测试）。 */
@Composable
fun MainScreen(
    uiState: UiState,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onThresholdChange: (Float) -> Unit,
    onDebounceChange: (Float) -> Unit,
    onReversedChange: (Boolean) -> Unit,
    onScreenModeChange: (ScreenMode) -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onResetSettings: () -> Unit,
    onOpenAuthorPage: () -> Unit,
    onOpenBackgroundPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 背景（含遮罩）由上层 AppBackground 绘制，这里只负责内容布局
    Box(modifier = modifier.fillMaxSize()) {
        // 开屏进场：内容整体淡入 + 轻微上滑（只播一次，旋转屏幕不会重播）
        var entered by rememberSaveable { mutableStateOf(false) }
        val enterProgress by animateFloatAsState(
            targetValue = if (entered) 1f else 0f,
            animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
            label = "screenEnter",
        )
        LaunchedEffect(Unit) { entered = true }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                // 分开加状态栏 / 导航栏留白：部分机型（如 MIX 2S 的手势导航条）
                // 在 safeDrawing 里算不全，导致底部内容被导航条压住
                .padding(
                    top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
                )
                .padding(
                    bottom = WindowInsets.navigationBars.asPaddingValues()
                        .calculateBottomPadding() + 4.dp,
                )
                .padding(horizontal = 16.dp)
                .graphicsLayer {
                    alpha = enterProgress
                    translationY = (1f - enterProgress) * 28.dp.toPx()
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TopBar(
                isDarkTheme = isDarkTheme,
                onToggleTheme = onToggleTheme,
                onOpenBackgroundPicker = onOpenBackgroundPicker,
            )

            Header(statusKind = uiState.statusKind)

            TiltCard(label = uiState.tiltLabel, hasSensor = uiState.isSensorAvailable != false)

            SettingSlider(
                title = "灵敏度（阈值，越大越不灵敏）",
                valueText = uiState.thresholdLabel,
                progress = uiState.thresholdProgress,
                valueRange = 0f..MikoSettings.THRESHOLD_MAX_PROGRESS.toFloat(),
                onChange = onThresholdChange,
            )

            SettingSlider(
                title = "防抖间隔（秒，防止连续触发）",
                valueText = uiState.debounceLabel,
                progress = uiState.debounceProgress,
                valueRange = 0f..MikoSettings.DEBOUNCE_MAX_PROGRESS.toFloat(),
                onChange = onDebounceChange,
            )

            DirectionRow(
                isReversed = uiState.isReversed,
                directionLabel = uiState.directionLabel,
                onReversedChange = onReversedChange,
            )

            ScreenModeRow(
                current = uiState.screenMode,
                onModeChange = onScreenModeChange,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onStartService,
                    enabled = !uiState.isServiceRunning,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        // 禁用态在浅色壁纸上容易"消失"，保留一个可见的灰底
                        disabledContainerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) { Text("开启服务", fontSize = 14.sp, maxLines = 1) }
                GlassButton(
                    text = "停止服务",
                    onClick = onStopService,
                    enabled = uiState.isServiceRunning,
                    activeColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp),
                    fontSize = 14.sp,
                )
            }

            // 恢复默认设置 + 版权/署名 并排一行，整体保持紧凑
            // 底栏：两个等宽槽位，与上面的「开启 / 停止服务」按钮左右边界完全对齐
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    GlassButton(
                        text = "恢复默认设置",
                        onClick = onResetSettings,
                        enabled = true,
                        activeColor = MaterialTheme.colorScheme.primary,
                        horizontalPadding = 12.dp,
                        verticalPadding = 5.dp,
                        fontSize = 12.sp,
                    )
                }

                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    AuthorNote(onOpenAuthorPage = onOpenAuthorPage)
                }
            }
        }
    }
}

/**
 * 顶部工具条：左上角深浅模式切换，右上角背景切换入口。
 */
@Composable
private fun TopBar(
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onOpenBackgroundPicker: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassButton(
            text = if (isDarkTheme) "深色" else "浅色",
            onClick = onToggleTheme,
            enabled = true,
            activeColor = MaterialTheme.colorScheme.primary,
            horizontalPadding = 12.dp,
            fontSize = 12.sp,
        )

        Spacer(modifier = Modifier.weight(1f))

        GlassButton(
            text = "切换背景",
            onClick = onOpenBackgroundPicker,
            enabled = true,
            activeColor = MaterialTheme.colorScheme.primary,
            horizontalPadding = 12.dp,
            fontSize = 12.sp,
        )
    }
}

/** 标题 + 服务状态。 */
@Composable
private fun Header(statusKind: StatusKind) {
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    val colors = MaterialTheme.colorScheme
    val runningColor = PaletteGenerator.successColor(null, isDark)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Miko",
            color = colors.primary,
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 26.sp,
                shadow = if (isDark) {
                    null
                } else {
                    Shadow(color = Color(0x33FFFFFF), blurRadius = 10f)
                },
            ),
        )
        Text(
            text = "左右倾斜切换音乐",
            style = MaterialTheme.typography.bodyLarge.copy(
                // 深色模式下壁纸被压暗，文字本身够亮，不再叠投影（否则会发灰）
                shadow = if (isDark) {
                    null
                } else {
                    Shadow(color = Color(0x4DFFFFFF), blurRadius = 8f)
                },
            ),
            color = colors.onBackground,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        if (statusKind == StatusKind.RUNNING) runningColor else colors.error,
                    ),
            )
            Spacer(modifier = Modifier.size(6.dp))
            Text(
                text = when (statusKind) {
                    StatusKind.RUNNING -> "服务运行中（通知栏常驻），倾斜切换音乐…"
                    StatusKind.STOPPED -> "服务已停止"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (statusKind == StatusKind.RUNNING) runningColor else colors.error,
            )
        }
    }
}

/**
 * 实时倾斜角度卡片。
 */
@Composable
private fun TiltCard(label: String, hasSensor: Boolean) {
    val colors = MaterialTheme.colorScheme
    // 数值变化时让文字呼吸式缩放一下，滑动更顺眼
    val scale by animateFloatAsState(
        targetValue = if (hasSensor) 1f else 0.95f,
        animationSpec = spring(dampingRatio = 0.6f),
        label = "tiltScale",
    )
    val angleColor by animateColorAsState(
        targetValue = if (hasSensor) colors.onSurface else colors.error,
        label = "tiltColor",
    )

    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 14.dp, horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "实时倾斜",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 40.sp),
                color = angleColor,
                textAlign = TextAlign.Center,
                modifier = Modifier.graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            )
            Text(
                text = "拿起手机左右倾斜试试",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant.copy(alpha = 0.85f),
            )
        }
    }
}

@Composable
private fun SettingSlider(
    title: String,
    valueText: String,
    progress: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 11.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Slider(
                value = progress,
                onValueChange = onChange,
                valueRange = valueRange,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun DirectionRow(
    isReversed: Boolean,
    directionLabel: String,
    onReversedChange: (Boolean) -> Unit,
) {
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "交换左右方向",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = directionLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = isReversed,
                onCheckedChange = onReversedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    checkedBorderColor = Color.Transparent,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                    uncheckedBorderColor = MaterialTheme.colorScheme.outline,
                ),
            )
        }
    }
}

/**
 * 屏幕方向选择：自动 / 竖屏 / 横屏。
 *
 * 加速度传感器的坐标系不随屏幕旋转，横屏时物理上的"左右歪"对应的是另一个轴。
 * 自动模式跟随系统旋转；部分游戏锁横屏但系统不跟着转时，可以手动指定。
 */
@Composable
private fun ScreenModeRow(
    current: ScreenMode,
    onModeChange: (ScreenMode) -> Unit,
) {
    GlassCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column {
                Text(
                    text = "屏幕方向",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "横屏打游戏时选「横屏」，否则会变成上下倾斜",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ScreenMode.entries.forEach { mode ->
                    val selected = mode == current
                    GlassButton(
                        text = mode.label,
                        onClick = { onModeChange(mode) },
                        enabled = true,
                        activeColor = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp),
                        horizontalPadding = 8.dp,
                        verticalPadding = 4.dp,
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

/**
 * 玻璃描边按钮。
 *
 * 不使用 Material 的 OutlinedButton：它在壁纸这种亮背景上，禁用态会把描边和文字
 * 一起压到 38% 透明度，几乎看不见。这里自己画，禁用时只降低饱和、不降低存在感。
 */
@Composable
private fun GlassButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    activeColor: Color,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
    verticalPadding: Dp = 8.dp,
    fontSize: TextUnit = 14.sp,
) {
    val borderColor = if (enabled) {
        activeColor.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.75f)
    }
    val textColor = if (enabled) activeColor else MaterialTheme.colorScheme.onSurfaceVariant

    // 按下反馈：缩放 + 背景加深，用动画过渡而不是瞬变
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    // 按钮在按下瞬间被禁用（例如点「开启服务」后服务立刻启动、按钮变灰）时，
    // Release 事件不会再送达，按压缩放会永久卡住。这里用 enabled 兜底复位。
    val pressed = isPressed && enabled
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(dampingRatio = 0.7f),
        label = "glassButtonScale",
    )
    val bgTarget = when {
        pressed -> activeColor.copy(alpha = 0.28f)
        enabled -> MaterialTheme.colorScheme.surface.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.82f)
    }
    val bgColor by animateColorAsState(bgTarget, label = "glassButtonBg")

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(20.dp))
            .background(bgColor)
            .border(BorderStroke(width = 1.5.dp, color = borderColor), RoundedCornerShape(20.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = activeColor),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            fontSize = fontSize,
            fontWeight = FontWeight.Medium,
            color = textColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

/**
 * 紧凑版权信息：和「恢复默认设置」并排。
 *
 * 第一行「by Miracles · 可随意更改使用学习」，第二行 GitHub 链接（可点击跳转）。
 * 整块使用小字号 + 宽松行距，既能塞进按钮旁边，又不至于糊成一团。
 */
@Composable
private fun AuthorNote(onOpenAuthorPage: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            // 底部正好压在樱花瓣和高光上，垫一层浅色玻璃底保证可读性
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.72f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        Text(
            text = "by Miracles · 可随意更改使用学习",
            fontSize = 9.sp,
            lineHeight = 11.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "github.com/yangjianxiang123",
            fontSize = 9.sp,
            lineHeight = 11.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(role = Role.Button, onClick = onOpenAuthorPage)
                .padding(vertical = 1.dp),
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 800)
@Composable
private fun MainScreenPreview() {
    val context = LocalContext.current
    val previewState = remember(context) {
        val previewSettings = MikoSettings.create(context)
        previewSettings.resetToDefaults()
        UiState(previewSettings).also { state ->
            state.tiltDegrees = 12.5f
            state.isSensorAvailable = true
        }
    }
    MikoTheme {
        AppBackground(selection = BackgroundSelection.BuiltIn(BuiltInBackground.DEFAULT)) {
            MainScreen(
                uiState = previewState,
                isDarkTheme = false,
                onToggleTheme = {},
                onThresholdChange = {},
                onDebounceChange = {},
                onReversedChange = {},
                onScreenModeChange = {},
                onStartService = {},
                onStopService = {},
                onResetSettings = {},
                onOpenAuthorPage = {},
                onOpenBackgroundPicker = {},
            )
        }
    }
}
