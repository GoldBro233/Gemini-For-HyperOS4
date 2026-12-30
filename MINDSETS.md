# MINDSETS — Gemini For HyperOS4 实现目标与设计思路

本文档记录 `Gemini-For-HyperOS4` 二次开发与重构过程中的**核心目标、系统架构、关键技术取舍、HyperOS 4 / Android 17 实机踩坑结论**以及**后续演进方向**，供后续迭代与维护参考。

---

## 一、实现目标（Goals）

本项目的最终目标是：**在国行小米 HyperOS 4（Android 15–17）设备上，将系统级助手与视觉搜索体验全面对齐 Pixel 原生 Gemini，让超级小爱体面退场，同时保持系统稳定性与可无损回退。**

围绕这一目标，拆解为五项工程准则：

1. **全入口对齐 Pixel 分工**
   - **电源键长按** → 唤起 **Gemini Overlay**（可选锁屏时使用），继续按住打开电源菜单，两个时长都可调。
   - **小白条长按** → 三选一：**Gemini**（默认）、**Circle to Search（圈定即搜）**、系统默认（小爱）。
   - **蓝牙耳机 / 线控 / AI 键 / 语音唤醒** → 统一路由到 **Gemini Overlay**，不再意外拉出超级小爱。
2. **安全边界清晰（零任意提权）**
   - `system_server` 中所有绕过系统权限检查的桥接点（`ContextualSearchManagerStub`、`VoiceInteractionManagerServiceStub`、`onTransact` 自测通道）必须经过严格的 **Caller UID / 包名白名单校验**，绝不向第三方普通应用敞开截屏或系统权限口子。
3. **稳定与高性能（零主线程阻塞）**
   - 绝不在 `system_server` 主线程执行 `Thread.sleep` 或同步长耗时操作；所有定时器与 VIS 恢复逻辑运行在独立后台 `HandlerThread` 上，异常全程隔离并在失败时安全回退。
4. **原生支持 libxposed API 102 热重载与实时配置**
   - 支持多进程（`system_server` / Google App）热重载；所有开关通过 `RemotePreferences` 即时生效，关闭总开关即恢复系统原来的助手设置和行为。
5. **遵循 HyperOS MIUIX 设计规范**
   - 设置页使用原生 **`top.yukonga.miuix.kmp`（MIUIX Compose）** 编写，视觉、交互、深浅色、边缘沉浸式与弹簧阻尼动效与 HyperOS 系统设置保持一致。

---

## 二、系统架构

模块只注入 `system_server` 和 Google App（[scope.list](app/src/main/resources/META-INF/xposed/scope.list)）：

```text
┌──────────────────────── 模块设置页 ────────────────────────┐
│ RemotePreferences ──► 配置同步                             │
│ IBinder.transact(0x5F474D49) ──► 请求 system_server 自测   │
└──────────────┬─────────────────────────────┬──────────────┘
┌──────────────▼───────────────────┐ ┌───────▼──────────────┐
│ system_server                    │ │ Google App           │
│ ├─ PowerKeyHook    电源键长按     │ │ └─ Pixel 9 Pro 伪装  │
│ ├─ VoiceEntryHook  小爱入口分流   │ │    Build / 系统属性  │
│ ├─ GeminiLauncher  VIS 会话      │ │    / 系统特性        │
│ ├─ CircleToSearchHooker 圈定即搜 │ └──────────────────────┘
│ └─ ConfigSync      设置备份与恢复 │
└──────────────────────────────────┘
```

---

## 三、核心实现思路与技术取舍

### 1. 电源键（`PowerKeyHook` + `GeminiLauncher`）
- **改写系统规则，不自建计时器**：
  - 早期版本在 `interceptPowerKeyDown/Up` 上自建计时器，再从四处拦截原生长按。两套计时会在 2–11ms 内先后触发，要靠去抖互斥；长按时长设到 500ms 以上时，原生规则仍会在 500ms 先触发，滑块不起作用。
  - 原生长按都汇聚到 `PowerKeyRule.onMiuiLongPress`。系统手势检测器每次按下都会读取 `getMiuiLongPressTimeoutMs()`，所以只需改写时长、长按、超长按（电源菜单）及其启用条件。超长按时长 `getVeryLongPressTimeoutMs()` 定义在父类 `MiuiSingleKeyRule`，要按实例过滤掉其他按键；它的下限（2 秒）高于唤起时长的上限（1.5 秒），保证先出 Gemini。音量组合键、连按、松手都由系统处理。
  - 长按在这里截住后，`power_button_long_press`、`long_press_power_launch_xiaoai` 和小爱的 `power_wakeup` 都不再起作用，因此不改写它们。
  - `SingleKeyGestureEvent.wasInteractiveOnGestureStart()` 在 Android 17 上返回的是相反的值，所以直接读 `mBeganFromNonInteractive`。
- **不阻塞系统线程**：手势回调运行在窗口策略线程，唤起放到独立的 `HandlerThread("GeminiMi")`。
- **只走 VIS 会话，不直接启动 `FloatyActivity`**：
  - HyperOS 的 `GreezeManagerService` 会冻结后台 Google App。此时 `showSessionForActiveService` 仍返回 `true`，但请求停在被冻结的进程里，表现为只有震动。旧方案直接启动 `FloatyActivity` 能弹出，只是因为启动 Activity 会顺带解冻，代价是 Google 自己拉起的窗口被 `CLEAR_TASK` 销毁重建。
  - 现在唤起前调用 `GreezeManagerService.thawUidAsync(uid, 1000, "activity_start")`，与系统启动 Activity 时的调用相同。
  - Google App 进程全部被杀后，首个会话请求约有一半会在它内部冷启动时丢失（实测 30 次丢 14 次）。若唤起时 `:search` 进程不在，1 秒内 Google App 一直没到前台就补发一次；期间每 100ms 看一次，出现过或屏幕已熄灭就不再补发，避免用户关掉后又弹出来。不能更早：Google App 会拒绝间隔过短的连续唤起（两次 `onShow` 相隔 158ms 被拒，435ms 通过）。放开自启动权限不能解决这个问题。
  - 进程还活着时也检查（500ms 内）：实测丢过一次，当时 Google App 冻结了 120 秒，解冻时同时处理积压的 `onLockscreenShown` 和模块热重载，会话 18ms 后被解绑，界面没有出现。单独重现“冻结期间锁屏”3 次都能弹出，原因未完全确定，由补发兜底。Gemini 已打开时再次请求不会把它关掉，补发没有副作用。
  - 重绑 VIS（`switchImplementationIfNeeded`）必须在主线程执行。新建实现时会创建 `Handler`，在没有 Looper 的 Binder 线程上会抛异常，并留下已关闭一半的 `mImpl`，此后每次重绑都失败，直到重启。

### 2. 小爱入口分流（`VoiceEntryHook` + `HookPolicy`）
- **在 `ActivityManagerService.startService` 分流，不进入小爱进程**：
  - 小爱 `VoiceService` 同时承接小白条手势（`ACTION_ASSIST` + `voice_assist_start_from_key=double_click_and_long_click_fullscreen_gesture_line`）、蓝牙耳机（`com.xiaoai.ACTION_BLUETOOTH_START_VOICEASSIST`）、线控（`ACTION_VOICE_COMMAND`）和语音唤醒（`com.miui.voicetrigger.ACTION_VOICE_TRIGGER_START_VOICEASSIST`）。
  - 早期版本在小爱的 `onStartCommand` 里拦截。这些入口用 `startForegroundService` 启动小爱，拦截后没有前台通知，约 30 秒后小爱因 `ForegroundServiceDidNotStartInTimeException` 崩溃。在启动之前分流就没有这个问题，也不需要跨进程提权。
  - 只处理系统应用发起的请求，避免第三方应用借小爱的导出服务弹出 Gemini。先检查调用方，再读取 Intent 的附加数据。
  - 唤起放到后台线程，不让桌面等待：VIS 需要重绑时最长要等 800ms。唤起失败时，用原调用方的身份补上原来的启动请求，回到小爱。
- **长按小白条的前提**：手势由桌面识别，只有显示提示线（`hide_gesture_line=0`）且 `NavLongPress` 是 `VoiceAssistant*` 时才会启动小爱，模块也才接得到。使用经典导航键（`force_fsg_nav_bar=0`）时，对应入口是 `long_press_home_key`，由系统按 `Settings.System` 里的同名设置启动小爱，走同一个三选一。设置页读取这些值，接不到时把选项变灰并说明原因。
- **开关互不影响**：小白条和主屏幕键只看自己的三选一，耳机和语音唤醒只看语音入口开关，来自电源键的请求交还给小爱。关闭某个开关，对应入口就回到系统原来的行为。
- **助手设置（`ConfigSync`）**：
  - 改动前把 `assistant`、`voice_interaction_service`、`voice_recognition_service`、`assist_structure_enabled`、`assist_screenshot_enabled` 存到 `/data/system/geminimi_original_settings.json`。不用 `Settings` 表保存，因为所有应用都能读到。
  - 恢复时只改仍等于模块写入值的项，不覆盖用户后来的选择。
  - `SettingsProvider` 有独立的类加载器，且不会触发模块的 `onPackageLoaded`；要从 `ServiceManager` 里 `settings` 服务对象的类上取。
  - 只在 `SettingsProvider` 一层防止小爱改回；`system_server` 内部的写入同样经过这里。**严禁将 `chain.proceed()` 包在会重试的 `try/catch` 内**，避免吞掉或重复执行系统合法的 `SecurityException`。

### 3. Google App 进程内 Pixel 完整伪装（适配 Android 17）
- **固定伪装为 Pixel 9 Pro，仅作用于 `com.google.android.googlequicksearchbox`**：
  1. **`Build.*` 7 个字段**：Android 17 限制了 `Field.accessFlags` 和 `Unsafe.objectFieldOffset(staticField)`，因此用 `Field.getOffset()` + `sun.misc.Unsafe.putObject(declaringClass, offset, value)` 写入静态槽位，并回读校验（`buildFields=7/7`）。
  2. **`SystemProperties.get`**：`ro.product.*`、`ro.hardware`、`ro.build.fingerprint` 与上面保持一致。
  3. **`hasSystemFeature`**：补上 `PIXEL_EXPERIENCE`、`GOOGLE_EXPERIENCE`、`NEXT_GENERATION_ASSISTANT` 等特性。
- **切换开关时结束 Google App 进程**：`Build.*` 是进程内的静态值，热重载无法还原，只有新进程才能得到正确的身份。

### 4. libxposed API 102 热重载与跨进程通信设计
- **多进程热重载完备性（`HookEntry`）**：
  - `onHotReloading` 中停止后台 `HandlerThread` 并注销配置监听，将进程身份、包名和目标 `ClassLoader` 装入纯 JDK `HashMap`（避免自定义类跨热重载 ClassLoader 强转失败）交给 `SavedInstanceState`。
  - `onHotReloaded` 先 unhook 全部旧句柄，跳过 `BootClassLoader` 恢复目标 `ClassLoader`，再按当前进程（`system_server` / Google App）分别重装。`SettingsProvider` 的 `ClassLoader` 不需要保存，重装时由 `ConfigSync` 重新获取。
- **`XposedService` 生命周期与冻结进程适配**：
  - `XposedServiceHelper.registerListener()` 首次分发后会清空内部缓存；通过进程级单例 `XposedServiceBridge` 一次性注册并缓存 `XposedService`，确保 Activity 旋转或重开后依然能立刻拿到活跃服务。
  - HyperOS 墓碑（`GreezeManager`）常会冻结后台 Google App 进程；「重新加载模块」加入 3 秒超时保护，避免 UI 按钮被冻结进程无限挂起，并清晰提示冻结进程将在下次唤醒时生效。
- **零 Hidden-API 限制的自测通道**：
  - 普通 App 进程（`targetSdk 36/37`）反射调用隐藏 AIDL 代理（如 `IContextualSearchManager$Stub.asInterface`）会被 Android 17 Hidden API 直接拒绝。
  - 模块设置页改用 100% 公开的 `IBinder.transact(0x5F474D49, ...)` 向 `voiceinteraction` 发送自测事务；`system_server` 侧在 `VoiceInteractionManagerServiceStub.onTransact` 中严格校验调用方 UID 属于本模块包名后，直接在 `system_server` 内部执行 Gemini 或 Circle to Search。

### 5. 设置页（`SettingsActivity.kt`）
- 使用 `top.yukonga.miuix.kmp`（MIUIX）组件，跟随系统深浅色。
- **主页只放用户会改的选项**；伪装、隐藏图标、测试、重新加载、日志和恢复默认放在「高级」。
- **状态卡只给结论**：绿色表示能用。作用域缺失、没有 Google App、默认助手不对时变为黄色，并写出具体问题和处理办法。
- **文案面向用户**：不出现 VIS、`FloatyActivity`、`ro.product.*` 之类的内部名称。
- 不能由用户判断该怎么选的参数不做成选项（伪装机型、预热、防改回）。

---

## 四、小米 15 Ultra（Android 17 / HyperOS 4）实机踩坑录

| 现象 | 实机定位根因 | 最终解法 |
|---|---|---|
| 原日志刷屏 30+ 条 `SecurityException: Package android does not belong to 10288` | `hookSettingsRewriteBlock` 把 `chain.proceed()` 放进 `try/catch` 并在 `catch` 中再次 `chain.proceed()`，反复吞掉并重试系统合法异常 | 所有 Hook 均将 `chain.proceed()` 移出 `try/catch`，仅包裹参数检查与改写逻辑 |
| 电源键一次长按在 2–11ms 内触发两次 | 自定义 500ms 计时器与 MIUI 原生 `PowerKeyRule` 并发撞线 | 去掉自建计时器，直接改写 `PowerKeyRule` |
| 小爱进程反复崩溃 | 在 `onStartCommand` 拦截前台服务，通知一直没有建立 | 改在 `ActivityManagerService.startService` 分流 |
| `Build.*` 伪装静默失败 `0/7` | Android 17 封锁 `Field.accessFlags`，且 ART 的 `Unsafe.objectFieldOffset` 拒绝静态字段 | 通过 `Field.getOffset()` 获取静态槽位偏移，再用 `Unsafe.putObject(declaringClass, offset, value)` 写入，实测 `7/7` |
| 启动时报 `ClassNotFoundException: SettingsProvider` | `SettingsProvider` 运行在 `system_server` 内但归属 `com.android.providers.settings` 独立子 `ClassLoader` | 系统服务启动后，从 `ServiceManager` 里 `settings` 服务对象的类上取它的 `ClassLoader` 再挂钩（`ConfigSync.installSettingsGuard`）；它不会触发 `onPackageLoaded` |
| App 内自测触发报 `hiddenapi ... api=blocked` | 非特权 App 进程反射调用隐藏 AIDL 代理被系统拦截 | 改为公开 `IBinder.transact(0x5F474D49)` 经由 `system_server` 认证桥接执行 |
| 「一键热重载」按钮卡住 28 秒 | Google App 进程被 HyperOS `GreezeManager` 冻结，直到下次唤醒才处理热重载回调 | 增加 3 秒超时兜底并给出清晰的冻结进程生效提示 |

---

## 五、后续演进方向（Roadmap）

1. **更多 Pixel 原生快捷场景**
   - 可选支持双击电源键或快捷设置瓷贴（Quick Settings Tile）直达 **Gemini Live** 实时语音对话。
   - 支持细粒度区分角落斜滑（Corner Swipe）与小白条长按手势。
2. **HyperOS 深度适配与兼容矩阵**
   - 持续跟踪 HyperOS 4 / Android 17 小版本对 `PowerKeyRule`、`ActivityManagerService` 和 `ContextualSearchManagerService` 的方法签名变更，必要时引入更健壮的特征匹配。
   - 探索对 `com.miui.voiceassistoverlay` / `com.miui.voiceassistProxy` 弹窗与引导的按需静默。
3. **体验与诊断完善**
   - 完善 Release 签名与自动化 CI 发布流（对齐 JDK 21 + Android SDK 37.2 + Gradle 9.9.3）。
