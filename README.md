# 应用音量混音器 (`apatch_audio_mixer`)

适用于 Android 16（API 36）的 APatch 模块，按音量键显示带应用图标的独立音量滑杆，也可在 APatch WebUI 中调节主音量和各应用独立音量。

## 模块信息

- **ID**: `apatch_audio_mixer`
- **版本**: `1.1.2` (`versionCode=4`)
- **适用系统**: Android 16（API 36）

## 文件结构

```text
.
├── module.prop         # APatch 模块元信息
├── boot-completed.sh   # 开机后安装悬浮面板 APK 并启动混音服务
├── install-panel.sh    # 安装并授权 panel.apk (SYSTEM_ALERT_WINDOW)
├── mixerctl            # 通过 Unix domain socket 控制混音服务的 CLI
├── uninstall.sh        # 卸载模块时停止服务、卸载 panel.apk 并清理状态文件
├── skip_mount          # 跳过系统挂载
├── mixer.jar           # 混音后台服务 (DEX)
├── panel.apk           # 悬浮音量面板应用 (local.apatch.mixer.panel)
└── webroot/            # APatch WebUI 界面
    ├── index.html
    ├── mixer.css
    └── mixer.js
```

> 说明：本仓库基于手机中已安装的 APatch 模块直接导出，仅包含运行所需的脚本、WebUI 资源以及编译产物 `mixer.jar` 与 `panel.apk`（不包含 Java/Android 源码）。

## 工作方式

1. `boot-completed.sh` 在系统启动完成后：
   - 等待用户 `0` 进入 `RUNNING_UNLOCKED` 状态，执行 `install-panel.sh` 安装 `panel.apk`（`local.apatch.mixer.panel`）并授予 `SYSTEM_ALERT_WINDOW` 权限。
   - 使用 `app_process` 启动 `mixer.jar` 中的 `Mixer` 服务（进程名 `apatch-audio-mixer`），状态与 socket 位于 `/data/adb/apatch_audio_mixer/`。
2. `mixerctl` 通过 `/data/adb/apatch_audio_mixer/control`（Unix socket）向后台服务发送 `status`、`master <vol>`、`app <uid> <vol>`、`reset`、`stop` 命令。
3. `webroot/` 提供 APatch WebUI，调用 `mixerctl` 读取与调节音量。
