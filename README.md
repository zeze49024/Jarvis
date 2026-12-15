# Jarvis

Android 10 及以上的中文实时语音与摄像头问答助手。通过原生 WebSocket 连接 [MOSS Live](https://platform.moss.cn/docs/reference/moss-live/)，使用自己的 MOSS API Key。

从 [Releases](https://github.com/zeze49024/Jarvis/releases) 下载签名 APK，在设置中配置密钥并测试连接。测试不申请媒体权限，可能计入用量。通话期间可静音、开关视频、选择音频输出和隐藏字幕。预览可拖动、点击缩放窗口、双指调焦。进入后台结束通话。视频画面和语音会发往 MOSS，请留意授权和平台计费。应用不保存通话历史。清除本地密钥不会撤销服务端 Key。

## 构建

需要 JDK 17 或 21、Android SDK 36、Node.js 22.12 以上和 npm。通过 ANDROID_HOME 或 android/local.properties 设置 SDK 路径。

```powershell
Set-Location ui
npm ci
Set-Location ../android
.\gradlew.bat testReleaseUnitTest assembleDebug
```

Gradle 会先将 Vue 界面打包到 APK。发布构建使用 assembleRelease，读取用户目录下 .jarvis/jarvis.jks（别名 jarvis）和 .jarvis/signing.properties（password 属性）。签名文件和密码禁止提交。调试包和公开版签名不同。

## 版本与验证

正式渠道仅接收稳定版，测试渠道也接收 alpha、beta 和 rc。检查 GitHub 最近 100 条发布，忽略草稿和较旧版本。下载后校验 GitHub SHA-256、应用标识、签名和版本，再调用系统安装程序。见 [版本记录](CHANGELOG.md) 和 [版本管理](AGENTS.md)。

首版为预发布测试。已在 Xiaomi 18 Pro 上检查安装、首页和设置。长时间通话、回声抑制、耳机切换、断线恢复、视频编码和跨芯片兼容性仍需实测。旋转屏幕会关闭摄像头，可手动重开。

界面基于 [LiquidGlass-Vue 0.5.2](https://github.com/TuDouPn/LiquidGlass-Vue/tree/d2d3757c2da58d0c140647f6e195c9f439d20d5d)。[第三方许可](ui/licenses.txt)
