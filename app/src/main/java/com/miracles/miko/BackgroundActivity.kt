package com.miracles.miko

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 背景选择页。
 *
 * - 内置背景：樱花图、渐变素色
 * - 自定义：从相册选一张图
 *
 * 选中的结果写入 [MikoSettings.backgroundChoice]，返回主界面后立即生效。
 */
class BackgroundActivity : ComponentActivity() {

    private lateinit var settings: MikoSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settings = MikoSettings.get(this)

        setContent {
            // 预览用：跟着当前主题走，方便直观看到深浅两种模式的效果
            MikoTheme {
                // 当前正在使用的背景
                var selection by remember { mutableStateOf(settings.backgroundChoice) }
                // 用户记住的自定义图片（即使当前没在用也保留，方便一键切回）
                var customUri by remember { mutableStateOf(settings.customBackgroundUri) }

                val pickImage = rememberImagePicker { uriString ->
                    // 持久读权限已在 rememberImagePicker 里申请，这里只管保存
                    settings.setCustomBackground(uriString)
                    customUri = uriString
                    selection = settings.backgroundChoice
                }

                BackgroundPickerScreen(
                    currentChoice = selection,
                    rememberedCustomUri = customUri,
                    onPickBuiltIn = { background ->
                        // 只切换使用中背景，不清除之前选过的图片
                        settings.useBuiltInBackground(background)
                        selection = settings.backgroundChoice
                    },
                    onPickImage = pickImage,
                    onUseCustom = {
                        customUri?.let { uri ->
                            settings.setCustomBackground(uri)
                            selection = settings.backgroundChoice
                        }
                    },
                    onClearCustom = {
                        settings.clearCustomBackground()
                        customUri = null
                        selection = settings.backgroundChoice
                    },
                    onDone = {
                        finish()
                        // 返回时向右滑出
                        @Suppress("DEPRECATION")
                        overridePendingTransition(R.anim.fade_in_slight, R.anim.slide_out_right)
                    },
                )
            }
        }
    }
}

@Composable
private fun BackgroundPickerScreen(
    currentChoice: String,
    rememberedCustomUri: String?,
    onPickBuiltIn: (BuiltInBackground) -> Unit,
    onPickImage: () -> Unit,
    onUseCustom: () -> Unit,
    onClearCustom: () -> Unit,
    onDone: () -> Unit,
) {
    val current = BackgroundSelection.parse(currentChoice)

    // 背景选择页是独立页面，用不透明实底，避免壁纸透上来干扰预览
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = if (androidx.compose.foundation.isSystemInDarkTheme()) {
            Color(0xFF141218)
        } else {
            Color(0xFFFFF8FC)
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(WindowInsets.safeDrawing.asPaddingValues())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 顶栏：返回 + 标题
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDone) {
                    Image(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = "返回",
                        modifier = Modifier.size(24.dp),
                    )
                }
                Text(
                    text = "切换背景",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            Text(
                text = "内置背景",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
            )

            // 内置背景：3 列网格（5 张壁纸 + 1 个渐变，共 6 项）
            BuiltInBackground.entries.chunked(3).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    rowItems.forEach { background ->
                        BackgroundTile(
                            selection = BackgroundSelection.BuiltIn(background),
                            label = background.label,
                            selected = current == BackgroundSelection.BuiltIn(background),
                            onClick = { onPickBuiltIn(background) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    // 最后一行不足 3 个时补空位，保证卡片宽度一致
                    repeat(3 - rowItems.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "我的图片",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onBackground,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 记住的图片一直显示在这里：切到内置背景后也能一键切回来
                BackgroundTile(
                    selection = rememberedCustomUri?.let { BackgroundSelection.Custom(it) },
                    label = when {
                        current is BackgroundSelection.Custom -> "当前图片"
                        rememberedCustomUri != null -> "我的图片"
                        else -> "未选择"
                    },
                    selected = current is BackgroundSelection.Custom,
                    onClick = if (rememberedCustomUri != null) onUseCustom else onPickImage,
                    modifier = Modifier.weight(1f),
                )
                AddBackgroundTile(
                    onClick = onPickImage,
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = when {
                    current is BackgroundSelection.Custom ->
                        "已使用自定义图片。点右侧「从相册选择」可以换一张。"

                    rememberedCustomUri != null ->
                        "点左侧缩略图可切回之前的图片，点右侧可重新选一张。"

                    else ->
                        "点右侧「从相册选择」挑一张图片作为背景。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (rememberedCustomUri != null) {
                Button(
                    onClick = onClearCustom,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) { Text("删除这张图片") }
            }

            Text(
                text = "背景会立即生效，不需要重启应用。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BackgroundTile(
    selection: BackgroundSelection?,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .border(
                width = if (selected) 2.5.dp else 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (selection != null) {
            BackgroundThumbnail(
                selection = selection,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(9f / 16f)
                    .clip(RoundedCornerShape(12.dp)),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(9f / 16f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "暂无图片",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        if (selected) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "使用中",
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun AddBackgroundTile(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .aspectRatio(9f / 16f)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "+",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "从相册选择",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
    }
}
