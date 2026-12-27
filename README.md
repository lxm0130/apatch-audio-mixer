# 应用音量混音器

在 Android 16 上按音量键，单独调低某个应用的声音，不改变系统主音量。仓库提供两种实现，**建议只启用一种**，避免重复显示面板或互相覆盖音量。

| 版本 | 面板 | 安装方式 |
| --- | --- | --- |
| [LSPosed 0.2.6](lsposed-module/README.md) | 系统音量面板内的竖向滑杆，无需额外悬浮窗 | 安装 APK，在 LSPosed 中勾选系统界面 |
| APatch 1.1.2 | 独立悬浮面板和 WebUI | 使用仓库根目录的 APatch 模块文件 |

## LSPosed 0.2.6 更新

[下载 LSPosed 0.2.6 APK](https://github.com/lxm0130/apatch-audio-mixer/releases/download/lsposed-v0.2.6/volume-mixer-lsposed.apk)

### 横屏音量面板优化

- 横屏沿用竖屏布局：顶部百分比、中间竖向滑杆、底部固定应用图标。
- 应用面板独立于系统音量条，整体略短于原生面板，不再撑高系统控件。
- 按原生滑杆实际位置对齐，消除铃声抽屉预留的大块空白。应用之间及其与系统音量条之间均保留 7 dp 间距。
- 修复横屏点击应用滑杆被误判为点击面板外部的问题。竖屏布局不变。

### 基础功能

- 修复模块过早创建 `Handler` 导致加载失败的问题，改为主线程消息循环就绪后再注册音频回调。
- 每个应用一根竖向滑杆，显示图标和百分比。向上拖动增大音量，向下拖动减小音量。应用较多时可左右滑动。
- 优先与原生音量条并排显示；找不到对应横向容器时，尝试在音量面板下方显示竖向滑杆。

安装后，在 LSPosed 中启用「应用音量混音器 (LSPosed)」，作用域只选择 **系统界面（`com.android.systemui`）**。重启手机，打开媒体应用并播放，再按音量键。没有符合条件的播放会话时不显示应用滑杆。

[下载页](https://github.com/lxm0130/apatch-audio-mixer/releases) · [安装、兼容性、构建与排错](lsposed-module/README.md)

## APatch 模块信息

- **ID**: `apatch_audio_mixer`
- **版本**: `1.1.2` (`versionCode=4`)
- **适用系统**: Android 16（API 36）

### APatch 文件结构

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

> 原 APatch 版来自已安装模块的导出，未包含 `mixer.jar` 和 `panel.apk` 的 Java 源码。新增的 `lsposed-module/` 是独立实现，包含源码，不需要打进 APatch 安装包。

### APatch 工作方式

1. `boot-completed.sh` 在系统启动完成后：
   - 等待用户 `0` 进入 `RUNNING_UNLOCKED` 状态，执行 `install-panel.sh` 安装 `panel.apk`（`local.apatch.mixer.panel`）并授予 `SYSTEM_ALERT_WINDOW` 权限。
   - 使用 `app_process` 启动 `mixer.jar` 中的 `Mixer` 服务（进程名 `apatch-audio-mixer`），状态与 socket 位于 `/data/adb/apatch_audio_mixer/`。
2. `mixerctl` 通过 `/data/adb/apatch_audio_mixer/control`（Unix socket）向后台服务发送 `status`、`master <vol>`、`app <uid> <vol>`、`reset`、`stop` 命令。
3. `webroot/` 提供 APatch WebUI，调用 `mixerctl` 读取与调节音量。
