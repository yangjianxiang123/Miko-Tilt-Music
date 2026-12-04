# Miko · 倾斜切歌

<img src="docs/social-preview.png" alt="Miko 倾斜切歌" width="100%" />

Miracles 的第一个安卓应用：**左右倾斜手机，就能切歌 / 翻视频。**

> 本软件由 Miracles 开发，可随意更改、使用与学习。

## 截图

<table>
  <tr>
    <td align="center"><b>浅色模式</b></td>
    <td align="center"><b>深色模式</b></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/01-main-light.png" width="320" /></td>
    <td><img src="docs/screenshots/03-main-dark.png" width="320" /></td>
  </tr>
  <tr>
    <td align="center"><b>服务运行中</b></td>
    <td align="center"><b>切换背景</b></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/02-running-light.png" width="320" /></td>
    <td><img src="docs/screenshots/04-background-picker.png" width="320" /></td>
  </tr>
</table>

> 截图取自小米 MIX 2S（1080×2160）。实际界面支持任意尺寸，内容放不下时会自动滚动。

## 功能

- 左右倾斜手机自动切歌（调用系统媒体按键：下一曲 / 上一曲）

  <sub>不止切歌：凡是响应「上一首 / 下一首」的 App 都能用，比如用它在抖音、快手这类短视频里划上一条 / 下一条。</sub>

- 前台服务 + 通知栏常驻，后台持续监听，锁屏也能用
- 实时倾斜角度显示，方便对照调节参数
- 灵敏度（触发阈值）可调：`0.5 ~ 8.0 m/s²`
- 防抖间隔可调：`0.5 ~ 3.0 秒`，避免一次性连切好几首
- 左右方向可交换
- 参数自动保存，重启应用、重启服务都不会丢

## 界面

- **玻璃质感卡片**：半透明底色 + 高光描边，壁纸清晰透出
- **深浅模式**：左上角一键切换，默认浅色
- **配色跟随壁纸**：从壁纸提取主色，自动生成整套 Material 3 配色
  - 内置 5 张壁纸（Arona / Plana / KEY / 柯伊 / 爱丽丝）+ 1 个纯色背景
  - 排除了近白、近黑与低饱和像素，避免被大片浅色"洗白"
  - 每张壁纸的配色只计算一次并缓存，切换后返回、冷启动都是首帧正确
- **切换背景**：内置壁纸、纯色背景（`#B4CFE4`），也可以从相册选任意图片
  - 选中的图片会申请持久读权限，重启应用后依然生效
  - 切回内置背景不会丢掉已选过的图片，可以一键切回
  - 深色图片在浅色模式下会自动铺亮纱，保证文字可读
- **动画**：按钮按压缩放、页面滑入滑出、开屏内容淡入上滑、倾斜数值弹性过渡
- **启动屏**：与壁纸同色系的渐变底，不显示图标，冷启动过渡自然

## 下载安装

直接下载 **[Miko-v1.0.3.apk](https://github.com/yangjianxiang123/Miko-Tilt-Music/releases/download/v1.0.3/Miko-v1.0.3.apk)**，或到
[Releases](https://github.com/yangjianxiang123/Miko-Tilt-Music/releases) 页面查看所有版本。然后在手机上安装。

| 项目 | 要求 |
| --- | --- |
| Android 版本 | 7.0（API 24）及以上 |
| 安装包大小 | 约 3.1 MB |
| 架构 | 通用（无原生库，任何机型都能装） |

### 安装步骤

1. 在手机上打开上面的 Releases 链接，下载 `Miko-v1.0.3.apk`
2. 点击下载好的文件安装。如果提示「禁止安装未知来源应用」，
   按提示允许浏览器（或文件管理器）安装应用即可
3. 首次启动会请求**通知权限**，建议允许——否则通知栏常驻状态看不到
4. 打开应用后，点「开启服务」，通知栏出现常驻通知就表示正常运行了

> 小米 / 红米用户注意：系统会额外提示「未知来源应用安装」，
> 需要在「设置 → 应用设置 → 授权管理 → 安装未知应用」里给对应的浏览器或文件管理器授权。
> 另外 MIUI / HyperOS 的省电策略比较激进，建议在
> 「设置 → 应用设置 → Miko → 省电策略」里选择「无限制」，避免后台被清掉。

### 从源码构建

```bash
./gradlew :app:assembleRelease
```

Release 包需要签名。把密钥信息写进 `local.properties`（该文件不入库）：

```properties
MIKO_STORE_FILE=keystore/miko-release.jks
MIKO_STORE_PASSWORD=你的密码
MIKO_KEY_ALIAS=你的别名
MIKO_KEY_PASSWORD=你的密钥密码
```

没有配置签名时会跳过签名，构建出的 APK 无法直接安装。

## 环境要求

| 项目 | 版本 |
| --- | --- |
| Android Studio | 新版（支持 AGP 9） |
| AGP | 9.5.2 |
| Kotlin | 2.2.10 |
| Gradle | 9.6.0（wrapper 自带） |
| 界面 | Jetpack Compose（Material 3） |
| compileSdk / targetSdk | 37 |
| minSdk | 24（Android 7.0） |

## 构建

```bash
# 调试包
./gradlew :app:assembleDebug

# 单元测试
./gradlew :app:testDebugUnitTest
```

输出位于 `app/build/outputs/apk/debug/app-debug.apk`。

> 首次构建会从国内镜像（腾讯云 / 阿里云）下载依赖，需要能访问这些镜像。

## 权限说明

| 权限 | 用途 |
| --- | --- |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | 前台服务常驻通知栏，后台持续监听 |
| `POST_NOTIFICATIONS` | Android 13+ 显示常驻通知（运行时申请） |

## 使用说明

1. 打开应用，看到「实时倾斜」的读数
2. 左右倾斜手机，观察角度变化，据此调「灵敏度」
3. 觉得容易连续触发，就调大「防抖间隔」
4. 点「开启服务」，通知栏出现常驻通知后即可切到后台
5. 想反过来：「交换左右方向」打开
6. 换壁纸：点右上角「切换背景」

## 项目结构

```
app/src/main/java/com/miracles/miko/
├── MainActivity.kt          # 主界面（Compose）、顶部工具条、底栏
├── MikoSettings.kt          # 参数 / 主题 / 背景的持久化，倾斜角度读取
├── MusicControlService.kt   # 前台服务：传感器监听 + 媒体按键
├── MikoApp.kt               # Application：冷启动预热背景图与配色
├── BackgroundActivity.kt    # 背景选择页
├── Backgrounds.kt           # 背景绘制、玻璃卡片、图片选择与解码
├── PaletteGenerator.kt      # 从壁纸取色并生成 Material 3 配色
└── ui/theme/Theme.kt        # 默认配色与中文排版
```

## 已知限制

这个项目是个人练手作品，**不追求完美**，下面这些地方是有意保留或暂时没处理的：

- **媒体按键依赖系统播放器**：倾斜触发的是系统媒体按键（下一曲 / 上一曲），
  如果当前没有正在播放的音乐 App，或者播放器不响应媒体按键，就不会有反应。
  这是 Android 的既有约定，不是本应用能绕开的。
- **倾斜识别的误触**：只看 X 轴加速度做判断，没有做姿态航向或机器学习识别。
  躺着侧身看手机、走路晃动时可能误触发。可以通过调大「灵敏度」和「防抖间隔」缓解。
- **没有兜底的主题色**：配色是从壁纸主色算出来的，如果用户选的图片颜色极其单一
  （比如纯黑纯白），会自动回退到默认配色，效果可能不如预期。
- **自定义图片占用存储**：从相册选图时只保存了 URI 引用，没有复制图片本身。
  如果原图被删除或移动到别处，背景会回退成内置壁纸。
- **小屏适配**：在 720dp 高的屏幕（如 MIX 2S）上内容刚好铺满一屏，
  再小的屏幕或系统字体调到最大时，底部可能需要滑动才能看到。
- **单一设备验证**：目前只在小米 MIX 2S（Android 17 / HyperOS 4）上实测过，
  其他厂商 ROM 的通知常驻策略、后台保活表现可能有差异。
- **深浅模式不跟随系统**：默认浅色，切换是一次性的手动选择，不会随系统深色模式自动变化。

## 版本历史

- **Kotlin 重构**：界面从 AppCompat + XML 改为 Jetpack Compose（Material 3）；
  灵敏度 / 防抖 / 方向参数改为持久化保存（原 Java 版用静态字段，服务重启会丢）；
  修正了左右方向文案与实际行为不一致的问题；滑块换算改用四舍五入，修掉浮点误差导致的回退一格
- **玻璃质感与配色**：半透明玻璃卡片 + 高光描边；左上角深浅模式切换（默认浅色）；
  从壁纸提取主色的 Material 3 配色生成器；每张壁纸的配色单独缓存，冷启动和切换后首帧即正确
- **背景系统**：独立背景选择页，5 张内置壁纸 + 纯色背景（`#B4CFE4`）+ 相册自选图片；
  相册图片申请持久读权限，重启后依然生效；切回内置背景不会丢失已选图片
- **动效与细节**：按钮按压缩放、页面滑入滑出、开屏内容淡入上滑、倾斜数值弹性过渡；
  启动屏改为与壁纸同色系且不显示图标；底栏与按钮左右对齐；新增应用图标
- **Java 初版**：左右倾斜切歌 + 前台服务保活

旧 Java 版本仍保留在提交历史中，可以随时取回：

```bash
git checkout e773ec4
```

或在 GitHub 上打开提交 [`e773ec4`](https://github.com/yangjianxiang123/Miko-Tilt-Music/commit/e773ec4) → **Code** → **Download ZIP**。

## 作者

- GitHub：[@yangjianxiang123](https://github.com/yangjianxiang123)

## 许可

本软件可随意更改、使用与学习。
