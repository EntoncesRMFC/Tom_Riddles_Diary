# Tom Riddle’s Diary · Parchment AI

[简体中文](#简体中文) · [English](#english)

## 简体中文

Parchment AI 是一款以汤姆·里德尔的日记为灵感的 Android 手写应用。在羊皮纸上写下问题，停笔后系统自动识别。识别成功时墨迹逐渐消散，DeepSeek 的回复会像回信一样浮现在纸上。

### 功能

- 支持简体中文和英文手写识别。首次使用某个语言时需联网下载模型，下载后可在设备端识别。下载失败可重试，识别失败时可以继续补写。
- 通过 DeepSeek API 流式显示回复。每次请求发送当前一轮识别出的文字，问答记录保留在当前会话内。回信失败时可重试对应条目，清屏会取消进行中的请求。
- 模拟钢笔笔锋与墨水消散效果，提供三种回复字体样式。

### 构建与使用

1. 安装 Android SDK Platform 34。使用 Android Studio 自带的 JDK，或为命令行构建安装 JDK 17 或 21。运行需要 Android 13（API 33）或更高版本。
2. 用 Android Studio 打开仓库根目录并运行 `app`，也可以在根目录通过 Gradle Wrapper 构建调试 APK。

   | 系统 | 命令 |
   | --- | --- |
   | Windows PowerShell | `.\gradlew.bat :app:assembleDebug` |
   | macOS / Linux | `./gradlew :app:assembleDebug` |

   APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。命令行构建需要通过 `ANDROID_HOME` 或本地 `local.properties` 指定 Android SDK。

3. 启动应用，在右下角的设置中选择语言，填写并验证自己的 DeepSeek API Key。返回纸面后即可手写提问。API Key 保存在设备上的应用偏好设置中。

### v0.0.5 性能

书写过程中复用已完成的笔迹绘制和识别数据，回答排版直接查找可用的纸面间隙。Pixel 模拟器上，200 条问答的位置计算从 3.88 毫秒降至 0.023 毫秒，约快 167 倍。这个结果仅覆盖位置计算。离线书写回放的帧耗时中位数从 29 毫秒降至 24 毫秒，卡顿比例随轮次波动。DeepSeek 在线响应耗时未测量。[排版基准源码](benchmarks/AnswerPlacementBenchmark.kt) · [书写回放脚本](benchmarks/replay-handwriting.sh)

## English

Parchment AI is an Android handwriting app inspired by Tom Riddle’s diary. Write a question on the parchment and pause for recognition. Once the app recognizes your handwriting, the ink fades and DeepSeek’s reply streams onto the page.

### Features

- Switch between Simplified Chinese and English. The app downloads each handwriting model on first use, then recognizes strokes on the device. Retry a failed download or keep writing if the app cannot recognize the ink.
- Replies stream through the DeepSeek API. Each request sends the recognized text from the current turn, and entries stay on the page for the current session. You can retry an individual reply. Clearing the page cancels replies in progress.
- Simulated fountain-pen strokes, an ink-dissolve animation, and three reply type styles.

### Build and run

1. Install Android SDK Platform 34. Use Android Studio’s bundled JDK, or install JDK 17 or 21 for command-line builds. The app requires Android 13 (API 33) or later.
2. Open the repository root in Android Studio and run the `app` module, or build a debug APK from the root with the Gradle Wrapper.

   | System | Command |
   | --- | --- |
   | Windows PowerShell | `.\gradlew.bat :app:assembleDebug` |
   | macOS / Linux | `./gradlew :app:assembleDebug` |

   The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. For command-line builds, set the Android SDK path with `ANDROID_HOME` or a local `local.properties` file.

3. Launch the app, open Settings in the lower-right corner, choose a language, and enter and verify your DeepSeek API key. Return to the parchment and write a question. The app stores the key in its on-device preferences.

### v0.0.5 performance

The app reuses drawing and recognition data for finished strokes and looks up available gaps when placing replies. On a Pixel emulator, placing 200 question-and-answer entries took 0.023 ms, down from 3.88 ms, about 167× faster for placement alone. Median frame time during offline handwriting replay fell from 29 ms to 24 ms, while the janky-frame rate varied by run. The benchmark excludes online DeepSeek latency. [Placement benchmark](benchmarks/AnswerPlacementBenchmark.kt) · [Handwriting replay script](benchmarks/replay-handwriting.sh)
