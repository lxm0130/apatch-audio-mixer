# 应用音量混音器 · LSPosed 0.2.6

包名 `com.local.volumemixer`，版本号 `8`。模块在 SystemUI 内显示应用音量条，不含独立启动界面，不需要 APatch 版的后台服务、WebUI 或悬浮窗授权。

[下载 0.2.6 APK](https://github.com/lxm0130/apatch-audio-mixer/releases/download/lsposed-v0.2.6/volume-mixer-lsposed.apk)

### 横屏音量面板优化

- 横屏沿用竖屏布局：顶部百分比、中间竖向滑杆、底部固定应用图标。
- 应用面板独立于系统音量条，整体略短于原生面板，不再撑高系统控件。
- 按原生滑杆实际位置对齐，消除铃声抽屉预留的大块空白。应用之间及其与系统音量条之间均保留 7 dp 间距。
- 修复横屏点击应用滑杆被误判为点击面板外部的问题。竖屏布局不变。

## 安装与使用

1. 如果正在使用 APatch 版，先停用旧版混音器，确保它的服务和悬浮面板不再运行。
2. 从 [GitHub Releases](https://github.com/lxm0130/apatch-audio-mixer/releases) 下载并安装 `volume-mixer-lsposed.apk`。不要把 APK 当作刷机 ZIP。
3. 在 LSPosed 中启用模块，作用域只勾选 **系统界面（`com.android.systemui`）**，无需勾选媒体应用或系统框架。安装或更新后重启设备。
4. 解锁并播放媒体，按音量键。在应用图标上方拖动竖条：向上增大、向下减小。百分比表示相对于原播放音量的比例，100% 是原音量，不是把系统音量调到最大。

同一 UID 的播放器共用一个设置。模块显示正在播放或仍保留暂停会话的应用，过滤通话用途的显示条目；播放器释放后，对应滑杆会消失。图标较多时左右滑动切换。设置保存在 SystemUI 的私有偏好中，调回 100% 即清除该 UID 的设置。

<img src="vertical-preview.png" width="228" alt="三个竖向应用音量条，示例音量分别为 5%、35%、65%">

上图是 Android 16 上独立渲染的控件预览，使用相同的测试图标，不是完整系统界面截图。

## 兼容性与排错

- 开发目标是 Android 16（API 36）上使用 `VolumeDialogImpl` 的 SystemUI。APK 最低可安装版本为 API 31，不代表所有系统都兼容。厂商定制音量面板、不同的系统私有接口及部分播放器可能不受支持。
- **只有系统音量条**：确认有媒体正在播放，检查作用域、模块开关和 LSPosed 安全模式。查看 LSPosed 模块日志中的 `[VolumeMixer]`。正常情况下会有 `Hooks installed` 和 `Registered AudioPlaybackCallback`；`Vertical mixer: beside=true` 表示找到原生横向容器，不能单凭此行判断滑杆已显示。
- **能拖动但音量不变**：检查日志是否有 `PlayerProxy.setVolume failed`；确认播放器还在运行且未被静音。系统主音量为零时，应用滑杆不会解除静音。
- **停用或回退**：建议先将各应用调回 100%，在 LSPosed 中停用模块并重启。若需要降级，可卸载模块 APK、安装此前备份的 APK，再重新选择作用域。无需清除系统界面数据。

## Windows 本地构建

准备 JDK 21、Android SDK Platform 36 和 Build Tools 36.0.0。默认使用 `JAVA_HOME` 和 `%LOCALAPPDATA%\Android\Sdk`，也可在仓库根目录指定路径：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\lsposed-module\build.ps1 -JdkDir "C:\Java\jdk-21" -SdkDir "C:\Android\Sdk" -BuildTools "36.0.0"
adb install -r .\lsposed-module\build\volume-mixer-lsposed.apk
```

`stubs/` 仅用于编译，不打入 APK。首次构建会在本目录生成本地调试签名 `debug.keystore`，请自行保管，不要提交。不同签名的 APK 无法直接覆盖安装。
