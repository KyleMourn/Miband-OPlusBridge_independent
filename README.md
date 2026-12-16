# 小米手环桥接

<img src="icon.png" width="96" alt="小米手环桥接">

用 Android 手机连接已绑定的小米手环：查看连接和电量、同步健康记录，并把手机通知和来电提示转到手环。在兼容的设备上，还可选用 ColorOS 设备空间或 OPPO 健康联动。

[下载正式版](https://github.com/KyleMourn/Miband-OPlusBridge_independent/releases/latest) · 社区项目，非小米、一加或 OPPO 官方应用。

## 使用前先看

- **系统**：Android 16 或更新版本。不同手机系统、手环固件和型号支持的功能不同。
- **手环**：面向已绑定设备，不替代官方应用完成出厂设备的初次绑定。一加 15＋小米手环 10 陶瓷版有既往真机记录；这不代表本版已覆盖所有设备和功能。
- **从旧版换到新版**：新版包名为 `io.github.kylemourn.mibandoplusbridge`，不会覆盖之前的独立版，也不会自动迁移绑定、设置或数据。先保留旧版，但不要让两版同时连接同一只手环；在新版重新导入并验证连接后再决定是否卸载旧版。

## 开始使用

1. 从 GitHub Releases 下载 APK，安装后按桥接界面指引授予所需权限。
2. 在「连接与绑定」导入已有绑定；已持有有效凭据的用户也可使用「首次连接（已有配对密钥）」。不要分享绑定凭据、配对截图或原始设备日志。
3. 在「概览」查看连接与电量，「健康」查看同步记录，「设备」管理佩戴和联动设置，「工具」使用闹钟、日程、天气和查找。

### 可选的 Root／LSPosed 联动

按功能选择作用域；框架需要支持 libxposed API 102（例如 [Vector](https://github.com/JingMatrix/Vector)）。

| 功能 | 相关宿主包名 |
| --- | --- |
| 从小米运动健康导入 | `com.mi.health` |
| OPPO 设备空间／健康联动 | `com.heytap.mydevices`、`com.heytap.health` |
| 一加内置天气 | `net.oneplus.weather` |
| 系统闹钟联动 | `com.coloros.alarmclock` 或 `com.oneplus.deskclock` |

新包名需要重新启用模块、按需选择作用域，并重启对应宿主。是否能回控闹钟、同步健康或读取系统天气，请以实际设备表现为准。

## 遇到问题

进「设备 → 集成与诊断」检查连接、模块状态和日志。手动协议采集是调试构建功能。提交公开 Issue 时，请写明桥接版本、系统、型号和复现步骤；不要上传未脱敏日志、原始协议采集、数据库或任何密钥。

## 构建与许可

JDK 21、Android SDK 37、Build Tools 36.0.0，使用 Gradle Wrapper 8.13：

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

正式版由本仓库的 GitHub Actions 签名构建。见 [NOTICE](NOTICE)、[测试与验收记录](docs/TESTING.md)和 [AGPL-3.0-or-later 许可证](LICENSE)。感谢 [Gadgetbridge](https://gadgetbridge.org/) 与 [AstroBox-NG](https://github.com/AstralSightStudios/AstroBox-NG)。
