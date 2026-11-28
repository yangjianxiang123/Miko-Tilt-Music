package com.miracles.miko

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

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

    /** Android 13+ 通知权限：无论用户是否允许，都继续启动前台服务。 */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            startMusicService()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        settings = MikoSettings.get(this)
        uiState = UiState(settings)
        val reader = TiltDisplayReader(
            context = this,
            onAngleChanged = { uiState.onTiltChanged(it) },
            onSensorUnavailable = { uiState.onSensorUnavailable() },
        )
        tiltReader = reader

        setContent {
            MikoTheme {
                MainScreen(
                    uiState = uiState,
                    onThresholdChange = uiState::onThresholdProgressChanged,
                    onDebounceChange = uiState::onDebounceProgressChanged,
                    onReversedChange = uiState::onReversedChanged,
                    onStartService = ::requestNotificationPermissionAndStart,
                    onStopService = ::stopMusicService,
                    onResetSettings = ::resetSettings,
                    onOpenAuthorPage = ::openAuthorPage,
                )
            }
        }

        // 前后台切换时只注册 / 注销"显示用"传感器与状态轮询。
        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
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
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startMusicService()
    }

    /** 开启前台服务：通知栏常驻保活，后台持续监听传感器。 */
    private fun startMusicService() {
        ContextCompat.startForegroundService(this, Intent(this, MusicControlService::class.java))
        uiState.refreshServiceState()
    }

    /** 停止前台服务。 */
    private fun stopMusicService() {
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
    onThresholdChange: (Float) -> Unit,
    onDebounceChange: (Float) -> Unit,
    onReversedChange: (Boolean) -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onResetSettings: () -> Unit,
    onOpenAuthorPage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val darkTheme = androidx.compose.foundation.isSystemInDarkTheme()

    // 背景图片来自窗口主题（bg.jpeg），这里只叠一层竖向渐变遮罩：
    // 顶部略淡、底部加深，既让背景图透出来，又保证深色文字的对比度。
    val scrim = if (darkTheme) {
        Brush.verticalGradient(
            listOf(Color(0xCC1A1220), Color(0xE61A1220), Color(0xF2140E1A)),
        )
    } else {
        Brush.verticalGradient(
            listOf(Color(0x66FFFFFF), Color(0xCCFFF6FB), Color(0xE6F3ECFA)),
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(scrim),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(WindowInsets.safeDrawing.asPaddingValues())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = onStartService,
                    enabled = !uiState.isServiceRunning,
                    modifier = Modifier.weight(1f),
                ) { Text("开启服务") }
                OutlinedButton(
                    onClick = onStopService,
                    enabled = uiState.isServiceRunning,
                    modifier = Modifier.weight(1f),
                ) { Text("停止服务") }
            }

            OutlinedButton(onClick = onResetSettings) { Text("恢复默认设置") }

            Spacer(modifier = Modifier.height(8.dp))

            AuthorFooter(onOpenAuthorPage = onOpenAuthorPage)
        }
    }
}

/** 标题 + 服务状态。 */
@Composable
private fun Header(statusKind: StatusKind) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "Miko",
            style = MaterialTheme.typography.titleLarge,
            fontSize = 30.sp,
            color = Accent,
        )
        Text(
            text = "左右倾斜切换音乐",
            style = MaterialTheme.typography.bodyLarge,
            color = Ink,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (statusKind == StatusKind.RUNNING) Mint else Ember),
            )
            Spacer(modifier = Modifier.size(6.dp))
            Text(
                text = when (statusKind) {
                    StatusKind.RUNNING -> "服务运行中（通知栏常驻），倾斜切换音乐…"
                    StatusKind.STOPPED -> "服务已停止"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (statusKind == StatusKind.RUNNING) Mint else Ember,
            )
        }
    }
}

/** 实时倾斜角度卡片。 */
@Composable
private fun TiltCard(label: String, hasSensor: Boolean) {
    ElevatedCard(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 18.dp, horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "实时倾斜",
                style = MaterialTheme.typography.bodySmall,
                color = InkSoft,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.displaySmall,
                color = if (hasSensor) Ink else Ember,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "拿起手机左右倾斜试试",
                style = MaterialTheme.typography.bodySmall,
                color = LinkSoft,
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
    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = Ink,
            )
            Slider(
                value = progress,
                onValueChange = onChange,
                valueRange = valueRange,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodySmall,
                color = Link,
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
    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "交换左右方向",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = Ink,
                )
                Text(
                    text = directionLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = LinkSoft,
                )
            }
            Switch(
                checked = isReversed,
                onCheckedChange = onReversedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Accent,
                    uncheckedThumbColor = Color.White,
                    uncheckedTrackColor = Color(0xFFB9ACC9),
                ),
            )
        }
    }
}

/**
 * 底部信息区：软件说明 + 开发者署名 + GitHub 主页链接。
 *
 * - 说明文字说明授权方式（可随意更改、使用与学习）
 * - 整行签名可点击，跳转作者 GitHub 主页
 */
@Composable
private fun AuthorFooter(onOpenAuthorPage: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HorizontalDivider(
            modifier = Modifier.fillMaxWidth(0.7f),
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
        )
        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "本软件由 Miracles 开发",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = Ink,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "可随意更改、使用与学习，欢迎自由定制。",
            style = MaterialTheme.typography.bodySmall,
            fontSize = 12.sp,
            color = LinkSoft,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 24.dp),
        )

        Spacer(modifier = Modifier.height(10.dp))

        // 可点击的 GitHub 主页链接（大点击热区 + 下划线 + 主题链接色）
        Text(
            text = "github.com/yangjianxiang123",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = Link,
            textAlign = TextAlign.Center,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onOpenAuthorPage)
                .padding(horizontal = 18.dp, vertical = 10.dp),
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
        MainScreen(
            uiState = previewState,
            onThresholdChange = {},
            onDebounceChange = {},
            onReversedChange = {},
            onStartService = {},
            onStopService = {},
            onResetSettings = {},
            onOpenAuthorPage = {},
        )
    }
}
