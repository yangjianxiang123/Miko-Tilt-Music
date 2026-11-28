# first-android-app

Miracles 的第一个安卓应用：**左右倾斜手机，就能切歌 / 翻视频。**

> 本软件由 Miracles 开发，可随意更改、使用与学习。

## 功能

- 左右倾斜手机自动切歌（调用系统媒体按键：下一曲 / 上一曲）
- 前台服务 + 通知栏常驻，后台持续监听，锁屏也能用
- 实时倾斜角度显示，方便对照调节参数
- 灵敏度（触发阈值）可调：`0.5 ~ 8.0 m/s²`
- 防抖间隔可调：`0.5 ~ 3.0 秒`，避免一次性连切好几首
- 左右方向可交换
- 参数自动保存，重启应用、重启服务都不会丢

## 环境要求

| 项目 | 版本 |
| --- | --- |
| Android Studio | 新版（支持 AGP 9） |
| AGP | 9.5.2 |
| Kotlin | 2.2.10 |
| Gradle | 9.6.0（wrapper 自带） |
| compileSdk / targetSdk | 37 |
| minSdk | 24（Android 7.0） |
| 界面 | Jetpack Compose（Material 3） |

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

## 项目结构

```
app/src/main/java/com/miracles/miko/
├── MainActivity.kt          # 主界面（Compose）
├── MikoSettings.kt          # 参数持久化 / 倾斜角度读取 / 界面状态
├── MusicControlService.kt   # 前台服务：传感器监听 + 媒体按键
└── ui/theme/Theme.kt        # 配色与中文排版
```

## 版本历史

- **Kotlin 重构**：界面改用 Jetpack Compose，参数改为持久化保存，修正了左右方向文案
- **Java 初版**：左右倾斜切歌 + 前台服务保活

旧 Java 版本仍保留在提交历史中，可以随时取回：

```bash
git checkout e773ec4
```

或在 GitHub 上打开提交 [`e773ec4`](https://github.com/yangjianxiang123/first-android-app/commit/e773ec4) → **Code** → **Download ZIP**。

## 作者

- GitHub：[@yangjianxiang123](https://github.com/yangjianxiang123)

## 许可

本软件可随意更改、使用与学习。
