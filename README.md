# 屏译球 · ScreenLens

Android 悬浮 OCR 翻译工具：点击悬浮球，框选当前屏幕中的文字，并在原位置显示中文翻译。

![应用首页](screenlens-main.png)

## 功能

- 可拖动的悬浮翻译按钮
- 长按悬浮球立即关闭，重新打开应用可直接恢复
- AccessibilityService 屏幕冻结与拖框选区
- APK 内置 ML Kit 中英联合 OCR 与自动语言识别模型
- 按需下载并缓存离线翻译模型，翻译为中文
- 结果显示在原选区附近，可随时关闭
- 截图仅在内存处理，不保存到相册、不由应用上传

## 使用

1. 安装 GitHub Releases 中的 APK。
2. 打开应用并点击“开启悬浮翻译”。
3. 首次在系统设置中开启“屏译球”无障碍服务；以后启动无需重复确认。
4. 切换到其他应用，点击“译”，拖动框选文字。

OCR 与语言识别模型随 APK 安装。受 ML Kit SDK 限制，翻译模型不能打入 APK，首次翻译某种语言时需要联网下载，之后保存在本机离线使用。Android 会阻止截取安全或 DRM 保护的窗口。

## 构建

需要 JDK 17 与 Android SDK 36：

```powershell
.\gradlew.bat assembleDebug
```

APK 输出到 `app/build/outputs/apk/debug/app-debug.apk`。

## 技术栈

- Java 17 / 原生 Android Views
- Android API 30–36
- AccessibilityService `takeScreenshot` + `TYPE_ACCESSIBILITY_OVERLAY`
- Google ML Kit Text Recognition、Language ID、Translation

## 当前状态

`assembleDebug`、`lintDebug`、捕获尺寸自检、模拟器安装与首页启动已通过。当前 Release 使用调试签名，仅用于直接体验和测试；正式分发应配置独立签名密钥。
