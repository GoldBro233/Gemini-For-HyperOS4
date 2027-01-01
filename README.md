# Gemini For HyperOS4

在国行小米 HyperOS 4（Android 15+）上，把系统入口替换为 Google 服务：

- **长按电源键** → 唤起 **Gemini Overlay**（替代超级小爱）
- **长按小白条（手势导航条）** → 唤起 **Gemini** 或 **Circle to Search（圈定即搜）**

基于 **libxposed API 102**（新 LSPosed 接口），支持热重载，方便在真机上迭代调试。
本模块以 `top.goldbro.gemini4hyper` 发布，版本号采用 CalVer（`YYYY.MM.DD_N`，N 是当天第几版）。

## 功能

**电源键 → Gemini**

- 长按电源键唤起 Gemini（默认 0.5 秒），继续按住打开电源菜单（默认 3 秒），两个时长都可调
- 两个时长相差不超过 1 秒时，达到唤起时长后松手才打开 Gemini，继续按住则只打开电源菜单，避免冷启动时菜单被打断
- Gemini 弹出后直接开始听，不用再点麦克风
- 熄屏时不触发；锁屏时默认不触发，可以在设置里打开
- Google App 被 HyperOS 冻结或已被清理时也能唤起

**其他小爱入口 → Gemini**

- 接管蓝牙耳机键、线控、AI 键和语音唤醒，小爱不会启动
- 说「小爱同学」也会打开 Gemini，但要先在小爱的设置里开启语音唤醒

**小白条 → Gemini 或圈定即搜**

- 长按小白条可选打开 Gemini（默认）、圈定即搜，或保持系统默认（小爱）；使用经典导航键时，这个选项改为控制长按主屏幕键
  - 小白条被隐藏，或系统没有把长按设为超级小爱时，该选项会变灰，并提示到哪里修改
- 触发失败时回到系统原来的行为
- 在 Google App 内伪装成 Pixel 9 Pro（圈定即搜的前提），不影响其他应用

**双指长按、三指上滑（默认不接管）**

- 双指长按屏幕默认是小爱识屏，可以改为打开 Gemini 或圈定即搜
- 三指上滑默认是小爱记忆，可以改为打开 Gemini
- 需要先在超级小爱的设置里打开「双指长按识屏」和「三指上滑创建记忆」，否则选项变灰
- AI 键和快捷键的“小爱记忆”始终由小爱响应

**可以恢复**

- 每个入口都有独立开关，关闭后回到系统原来的行为
- 关闭「启用模块」或最后一个可用的 Gemini 入口时，自动恢复原来的助手。暂不可用的手势保留选择，重新打开后生效
- 屏幕截图与屏幕内容权限由系统设置控制，模块不会主动打开。使用旧版备份时，停用仍会恢复旧版改过且你未另行修改的选项
- 设置改动立即生效，不用重启

## 适用范围

- 国行 / 小米 HyperOS 4、Android 15+ 设备。只在小米 15 Ultra（Android 17）上实测过，其他机型只[核对过系统代码](EVIDENCES.md#二其他机型的静态核对)
- 已安装支持 API 102 的 LSPosed，且已为模块勾选作用域
- 已安装并完成初始化的 Google App 与 Gemini

## 安装

1. 从 [GitHub Releases](https://github.com/GoldBro233/Gemini-For-HyperOS4/releases) 下载并安装 APK
2. 在 LSPosed 中启用模块 **Gemini For HyperOS4**
3. 作用域勾选：

   | 包名 | 用途 |
   |---|---|
   | `system` | 电源键、小爱入口、圈定即搜 |
   | `com.google.android.googlequicksearchbox` | 设备伪装（圈定即搜的前提） |

4. 重启设备

## 从旧包名迁移

旧版（`io.github.fulu2778.geminimi`，以及 2026.12.0 的 `top.goldbro.gitea.gemini4hyper`）和新版是不同的应用，不能覆盖安装，设置也不会保留：

1. 在旧版设置页关闭「启用模块」，再卸载旧版。新旧版本不要同时启用。
2. 按上面的步骤安装并启用新版，然后重启。

## 卸载或停用

先在设置页关闭「启用模块」，等状态卡确认恢复后再停用或卸载。若提示恢复失败，请保留模块和备份，解决问题后重新加载模块重试。
从没有「启用模块」开关的旧版本升级时，原来的助手设置没有保存过，需要自己到系统设置的「默认应用」里选回来。

## 排障

设置页顶部会列出需要处理的问题；「高级」里可以直接测试 Gemini 和圈定即搜。

日志统一带 `[GeminiMi]`，可以在 LSPosed 的日志页面查看，或者：

```text
adb logcat | grep GeminiMi
```

正常启动应看到：

```text
PowerKeyRule.onMiuiLongPress hooked
showSessionForActiveService hooked
startService hooked
contextual search hooked
Pixel spoof applied buildFields=7/7          （Google App 进程）
```

触发时应看到：

```text
Gemini session requested (source=...)        （电源键、小白条或小爱入口 → Gemini）
Circle to Search requested                   （小白条 → 圈定即搜）
```

常见问题：

- 长按电源键没有反应：确认已勾选 `system` 作用域，并且日志里没有 `not found`。
- 锁屏时唤起没有界面：在系统设置里允许 Google 应用的「锁屏显示」权限。
- 弹出后没有开始听：在系统设置里允许 Google 应用（不是 Gemini 应用）使用麦克风。
- 小白条打开的不是所选功能：打开「记录详细日志」再试一次，查看 `XiaoAi service action=...` 一行。
- 圈定即搜没有界面：确认 Google App 进程出现 `Pixel spoof applied`。Google App 更新后
  可能收紧设备检测，若失效请在 Issue 附上日志。

反馈问题时请提供：设备型号、HyperOS/Android 版本、Google App/Gemini 版本、上述日志。

## 已知限制

- Gemini Overlay 为**静态快照**样式（与原生行为一致）；长按偶尔会复用上一次的
  会话画面。这与「小白条圈定即搜」的实时取色是 Google 两个不同入口，
  无法在同一次触发里兼得两者外观。
- 小白条圈搜依赖把 Google App 伪装成 Pixel 9 Pro；伪装仅作用于 Google 进程，
  不影响其它进程判断。
- HyperOS 各版本会改动 `PowerKeyRule` 等内部类的方法名，
  换 ROM 版本后可能需要按新方法名适配。

## 工作原理（简述）

- `PowerKeyHook`：改写 HyperOS 自己的电源键规则（`PowerKeyRule`），组合键、连按和松手仍由系统处理。
- `VoiceEntryHook`：在系统启动小爱 `VoiceService` 之前，把请求转给 Gemini 或圈定即搜。
- `GeminiLauncher`：通过系统 VoiceInteraction 会话唤起 Gemini。
- `CircleToSearchHooker`：启用系统的圈定即搜服务并指向 Google；在 Google App 进程做设备伪装。
- `ConfigSync`：保存、写入和恢复系统助手设置，并让设置改动立即生效。

## 开发

要求 JDK 21 + Android SDK 37.2（build-tools 37.0.0）；`libxposed` 的 api/interface/service jar 已随仓库放在
`app/libs/libxposed/`。

```text
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

调试产物为：

```text
app/build/outputs/apk/debug/app-debug.apk
```

设计取舍见 [MINDSETS.md](MINDSETS.md)，反编译和实测依据见 [EVIDENCES.md](EVIDENCES.md)。

发布新版：更新 `app/build.gradle` 里的 `versionCode` 和 `versionName`，再推送签名标签 `v<versionName>`。
Gitea 和 GitHub 的 CI 会各自编译正式签名的 APK，并以标签说明作为发布说明创建 Release。

## 参考与致谢

- **MiCTS**（[parallelcc/MiCTS](https://github.com/parallelcc/MiCTS)）：
  「长按小白条 → 圈定即搜」的触发思路与实现参考，包括走系统
  ContextualSearch 服务（`startContextualSearch`）、CSMSHooker /
  NativeLauncherTrigger 等概念；其中面向 Android 17 / HyperOS 4 的适配
  参考了社区用户提交的 PR / fork 版本。
- **GeminiMi**（[SherlockChiang/Gemini-mi](https://github.com/SherlockChiang/Gemini-mi)）：
  本模块的前身（原 `com.vince.geminimi`），电源键 Gemini Overlay 的设计与
  守护助手设置的思路源自该项目。
- **libxposed**（[libxposed/api](https://github.com/libxposed/api)）：
  模块基于 libxposed **API 102** 接口实现（热重载、HookHandle 等）。
- **LSPosed**：模块运行的 Xposed 框架。

## 仓库

- 本仓库：[Goldbro233/Gemini-For-HyperOS4](https://gitea.goldbro.top/Goldbro233/Gemini-For-HyperOS4)，在上游基础上重写并独立维护
- 上游：[fulu2778/Gemini-For-HyperOS4](https://github.com/fulu2778/Gemini-For-HyperOS4)
- 前身 GeminiMi（`com.vince.geminimi`，SherlockChiang/Gemini-mi）见「参考与致谢」
