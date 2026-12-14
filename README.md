# BandFrame

<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="BandFrame 应用图标" width="92">

面向三星 **One UI 9** 的状态栏自定义模块。可以恢复被隐藏的状态栏图标，调整 5G、LTE、信号格和通话徽标，并把当前数据卡的载波聚合信息显示在状态栏。

*An Xposed module for Samsung One UI 9 that customizes status-bar icons and displays serving-carrier information from Samsung ServiceMode.*

**v1.63 测试版** · [下载 APK](https://github.com/fz911a/BandFrame/releases/download/v1.63/BandFrame-OneUI9-zh-v1.63.apk) · [查看发布说明](https://github.com/fz911a/BandFrame/releases/tag/v1.63)

## 效果预览

以下为状态栏样式示意。实际字号、间距和内容随设备、所选样式及 ServiceMode 上报而变化。

**组网徽标 · SA、NSA 和 NR-DC**

<img src="docs/previews/network-mode-badges.png" alt="SA、NSA 和含毫米波的 NR-DC 双行状态栏徽标示意" width="680">

**载波徽标 · 双行计数、总带宽和紧凑布局**

<img src="docs/previews/carrier-badges.png" alt="双行显示 2CC、LTE 加 NR 载波数和 120 MHz 下行总带宽的示意" width="680">

<img src="docs/previews/compact-carrier-badges.png" alt="紧凑载波数、带宽和频段布局示意" width="680">

**VoLTE 徽标 · 卡 1、卡 2 和双卡合并**

<img src="docs/previews/volte-badges.png" alt="卡 1 和卡 2 独立 VoLTE 徽标及双卡合并徽标示意" width="620">

## 功能

| 功能 | 内容 |
| --- | --- |
| 5G 和 LTE 图标 | 支持中国版、T-Mobile、Verizon、AT&T、UScellular 等样式。5G 徽标可跟随系统普通和增强档位，也可固定所选样式。 |
| 信号格 | 三星默认、圆角、三星原厂四格和五格。Sprint 五格样式用于单卡。 |
| 通话与漫游徽标 | VoLTE、HD、VoWiFi、双卡 VoLTE 合并样式，以及多种漫游标识。 |
| 隐藏图标恢复 | 保留上游的 20 个开关，包括蓝牙、闹钟、免打扰、热点和隐私指示等。 |
| 载波徽标 | 支持 LTE、5G SA、NSA 和 NR-DC。可显示载波数、下行总带宽和代表频段，提供组网窄版和组网标签着色开关。 |
| 状态与诊断 | 检查模块状态、复制报告、采集 Root 日志、重载载波采集、重启 SystemUI，以及还原三星原厂显示。 |

## 载波徽标示例

| 场景 | 第一排 | 第二排 |
| --- | --- | --- |
| SA 单载波 | `SA PCC·100M` | `n79 Sub6` |
| SA 三载波 | `SA 3CC·230M` | `n79·n41 Sub6` |
| NSA，3 条 LTE + 2 条 NR | `NSA L3N2·250M` | `B3·n78` |
| NR-DC，含毫米波 | `NR-DC 7CC·700M` | `n77·n261 mmW` |

`PCC` 表示只读到主载波。带宽以 MHz 计，上报不完整时以 `—` 显示。状态栏最多展示两个代表频段，「数据卡载波信息」可查看本次解析到的全部下行载波。组网窄版也在第一排显示总带宽，文字会压窄以节省空间。

## 安装与使用

**测试系统为三星 One UI 9（Android 17）**。完整功能需要已 Root 的三星手机，以及能够加载 libxposed API 102 模块的框架，例如 [Vector](https://github.com/JingMatrix/Vector)。载波采集依赖三星 ServiceMode 和电话服务，不同机型、固件、运营商的兼容性可能不同。

### Root 和 ADB 权限

| 操作 | 所需权限 |
| --- | --- |
| 更换或恢复状态栏图标、显示载波徽标 | 需要 Xposed 模块框架将 BandFrame 加载到相应系统进程。推荐在已 Root 的设备上使用 Vector。 |
| 在应用里保存设置 | 需一次性授予 `WRITE_SECURE_SETTINGS`。可用 ADB 授权，也可在应用内通过 Root 授权，二选一。 |
| 在应用内启动或重载后台载波采集、读取 Root 日志、重启 SystemUI | 需要给 BandFrame 授予 Root。这些操作通过 `su` 执行。 |

**只有 ADB 授权的未 Root 手机无法启用 BandFrame 的状态栏功能。** 下方的 ADB 命令只授予写入设置的权限。

1. 安装 BandFrame APK。可从本仓库的 GitHub Releases 获取已发布版本，或按下文自行构建。
2. 在模块管理器启用 **BandFrame**，勾选 `com.android.systemui`。使用载波功能时，再勾选此固件上存在的三星与 Android 电话组件 `com.sec.phone`、`com.android.phone`、`com.sec.android.RilServiceModeApp`。项目内声明的包名见 [scope.list](app/src/main/resources/META-INF/xposed/scope.list)。
3. 首次启用模块并设置作用域后，重启一次手机以加载相关进程。保存设置可选以下任一方式。

   - **应用内 Root 授权**。打开 **状态与诊断 → 授权保存设置**，按 Root 管理器提示授权。
   - **ADB 授权**。打开手机的 USB 调试，把电脑连接到手机并允许调试，再在电脑终端执行：

     ```sh
     adb shell pm grant io.github.fragtion.statusback android.permission.WRITE_SECURE_SETTINGS
     ```

4. 回到 BandFrame 选择图标样式。要显示载波，选择任一「状态栏载波信息」样式，并允许后台采集的 Root 请求。需要时可在「数据卡载波信息」手动启动或重载采集。

日常修改样式会自动刷新。覆盖升级后，如需加载新版模块，可在应用内重启 SystemUI 并按需重载载波采集。APK 沿用上游包名 `io.github.fragtion.statusback`；签名一致且版本允许时，可覆盖安装并沿用原有设置。

## 兼容性与排查

- 自定义主要作用于手机顶部的主状态栏。载波数据取自三星 ServiceMode 的当前数据卡，启用显示后亮屏时通常每约 1.5 秒请求一次。运营商徽标属于界面样式，可与载波上报的组网模式分别变化。
- 图标恢复取决于系统是否提供对应图标。运营商将 Wi-Fi 通话徽标绘制在 Wi-Fi 图标内时，会继续使用三星显示。
- 状态栏空间会随屏幕、前摄和其他图标变化。大号 5G 徽标旁可尝试「组网窄版」。
- 载波数量或频段有差异时，可对照同一时刻原厂 ServiceMode 的主载波和 SCC，并在「数据卡载波信息」读取后台采集诊断。提交 Issue 时请附机型、固件版本、BandFrame 版本和相关日志片段。可先遮住截图中的个人识别信息。

## 从源码构建

需要 **JDK 17**、**Gradle 8.9** 和 **Android SDK Platform 35**。项目使用 Android Gradle Plugin 8.7.3。可直接用 Android Studio 打开仓库，或在仓库根目录运行：

```sh
gradle --no-daemon :app:assembleDebug
```

生成的 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。libxposed API 102 以 `compileOnly` 引入，由设备上的框架提供。

- 在 GitHub Actions 可手动运行 [One UI 9 测试包工作流](.github/workflows/statusback-oneui9-build.yml)，然后从该次运行下载 APK artifact。
- 正式发布可配置自己的签名。现有 Gradle 构建读取 `KEYSTORE_FILE`、`KEYSTORE_PASSWORD`、`KEY_ALIAS` 和 `KEY_PASSWORD`，然后运行 `gradle --no-daemon :app:assembleRelease`。
- 仓库继承的 [Build 工作流](.github/workflows/build.yml) 仍包含指向上游 Xposed 模块条目的可选发布步骤。独立发布时请使用自己的发布目标。

## 许可证与致谢

BandFrame 基于 Dimitri Pappas 的开源项目 StatusBack，并沿用上游的 libxposed 接入。[上游 StatusBack](https://github.com/fragtion/StatusBack)

本项目使用 MIT 许可证，版权声明见 [LICENSE](LICENSE)。
