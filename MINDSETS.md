# MINDSETS — Gemini For HyperOS4 实现目标与设计思路

本文档记录 `Gemini-For-HyperOS4` 二次开发与重构过程中的**核心目标、系统架构、关键技术取舍、HyperOS 4 / Android 17 实机踩坑结论**以及**后续演进方向**，供后续迭代与维护参考。

---

## 一、实现目标（Goals）

本项目的最终目标是：**在国行小米 HyperOS 4（Android 15–17）设备上，将系统级助手与视觉搜索体验全面对齐 Pixel 原生 Gemini，让超级小爱体面退场，同时保持系统稳定性与可无损回退。**

围绕这一目标，拆解为五项工程准则：

1. **全入口对齐 Pixel 分工**
   - **电源键长按** → 唤起 **Gemini Overlay**（支持自定义触发时长、原生电源菜单兜底、可选亮屏锁屏态）。
   - **小白条长按** → 唤起 **Circle to Search（圈定即搜）**。
   - **蓝牙耳机 / 线控 / 语音唤醒 / 其他 MIUI 语音快捷方式** → 统一路由到 **Gemini Overlay**，不再意外拉出超级小爱。
2. **安全边界清晰（零任意提权）**
   - `system_server` 中所有绕过系统权限检查的桥接点（`ContextualSearchManagerStub`、`VoiceInteractionManagerServiceStub`、`onTransact` 自测通道）必须经过严格的 **Caller UID / 包名白名单校验**，绝不向第三方普通应用敞开截屏或系统权限口子。
3. **稳定与高性能（零主线程阻塞）**
   - 绝不在 `system_server` 主线程执行 `Thread.sleep` 或同步长耗时操作；所有定时器与 VIS 恢复逻辑运行在独立后台 `HandlerThread` 上，异常全程隔离并在失败时安全回退。
4. **原生支持 libxposed API 102 热重载与实时配置**
   - 完整支持多进程（`system_server` / 小爱 / Google App）无感热重载，且所有关键行为通过 `RemotePreferences` 动态生效，关闭总开关即可无损恢复系统原生行为。
5. **遵循 HyperOS MIUIX 设计规范**
   - 设置页使用原生 **`top.yukonga.miuix.kmp`（MIUIX Compose）** 编写，视觉、交互、深浅色、边缘沉浸式与弹簧阻尼动效与 HyperOS 系统设置保持一致。

---

## 二、系统架构与四进程协同

模块通过 [scope.list](app/src/main/resources/META-INF/xposed/scope.list) 静态注入三个系统/应用进程，并与模块自身设置页协作：

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                    io.github.fulu2778.geminimi (UI)                     │
│  MIUIX Compose SettingsActivity + XposedServiceBridge                   │
│  ├─ RemotePreferences ──► 实时同步配置到所有被注入进程                     │
│  ├─ XposedService.hotReloadModule() ──► 一键多进程热重载                  │
│  └─ IBinder.transact(0x5F474D49) ──► 公开事务码触发 system_server 自测    │
└────────────────────────────────────┬────────────────────────────────────┘
                                     │
┌────────────────────────────────────▼────────────────────────────────────┐
│                       system (system_server)                            │
│  1. Api102PowerKeyHook                                                  │
│     ├─ interceptPowerKeyDown/Up + 独立 HandlerThread 定时状态机           │
│     ├─ ShortCutActionsUtils / PowerKeyRule / PhoneWindowManager 接管     │
│     ├─ VoiceInteractionManagerServiceStub 僵死会话重置 + 授权跨进程桥接   │
│     ├─ onTransact(0x5F474D49) 模块自测专用认证通道                        │
│     ├─ SettingsProvider (子 ClassLoader) + Settings$Secure 双层防回写     │
│     └─ 开机写入助手配置 + 15s 后 VIS 预热                                │
│  2. CircleToSearchHooker (system_server 侧)                             │
│     ├─ SystemServer.deviceHasConfigString 启用 CS 服务                   │
│     └─ ContextualSearchManagerStub 白名单鉴权 + BYPASS + Google Provider │
└──────────────────┬───────────────────────────────────┬──────────────────┘
                   │                                   │
┌──────────────────▼─────────────────┐  ┌──────────────▼──────────────────┐
│     com.miui.voiceassist (小爱)     │  │ com.google.android.             │
│  ├─ SharedPreferencesImpl          │  │ googlequicksearchbox (Google)   │
│  │  强制 power_wakeup=false        │  │ ├─ Build.* 7/7 字段伪装          │
│  └─ VoiceService.onStartCommand    │  │ │  (Field.getOffset + Unsafe)   │
│     ├─ 小白条 ACTION_ASSIST → CS    │  │ ├─ SystemProperties.get 同步伪装 │
│     └─ 蓝牙/线控/语音唤醒 → Gemini  │  │ └─ hasSystemFeature 注入 Pixel  │
└────────────────────────────────────┘  │    Experience 系统特性           │
                                        └─────────────────────────────────┘
```

---

## 三、核心实现思路与技术取舍

### 1. 电源键状态机与防双触发（`Api102PowerKeyHook`）
- **为什么不直接用主线程 `Handler`？**
  - 原实现将定时器挂在 `Looper.getMainLooper()`，当 VIS 会话需要重置时会同步 `Thread.sleep`，直接冻结 `system_server` 主线程长达 2.5 秒。
  - 重构后改为独立 `HandlerThread("GeminiMi-PowerKey")` 承担定时与 VIS 调用，仅把 `showGlobalActions()` 投递回主线程，并禁止任何主线程路径上的 `Thread.sleep`。
- **并发、防误触与防松手熄屏**：
  - 所有电源键状态置于 `POWER_LOCK` 保护下，引入单调递增的 `sPressGeneration` 代数校验，确保过期定时回调绝不会误伤下一次按键；每次按下/抬起同时取消 `sPowerTimer` 与 `sPowerMenuTimer`。
  - 检查 `interactive`（息屏不触发）、`KeyguardManager.isKeyguardLocked`（锁屏按开关控制，锁屏态仅走纯 VIS 会话）、音量组合键状态（避免电源+音量下截屏时误弹 Gemini）。
  - 在 Gemini 消费长按后，主动写 `mPowerKeyHandled = true` 并调用 `mSingleKeyGestureDetector.reset()`，避免在 500ms 震动后立即松手被系统误判为短按熄屏。
- **双触发根治**：
  - 实机发现自定义 500ms 计时器与 MIUI 原生 `PowerKeyRule` 会以 2–11ms 间隔同时撞线。在 `sendAssist()` 入口加 800ms 时间窗互斥去抖并同步置位 `sTimerFired`，确保单次长按严格只拉起一次 Overlay。
- **只走 VIS 会话，不直接启动 `FloatyActivity`**：
  - HyperOS 的 `GreezeManagerService` 会冻结后台 Google App。此时 `showSessionForActiveService` 仍返回 `true`，但请求停在被冻结的进程里，表现为只有震动。旧方案直接启动 `FloatyActivity` 能弹出，只是因为启动 Activity 会顺带解冻，代价是 Google 自己拉起的窗口被 `CLEAR_TASK` 销毁重建。
  - 现在唤起前调用 `GreezeManagerService.thawUidAsync(uid, 1000, "activity_start")`，与系统启动 Activity 时的调用相同。
  - Google App 进程全部被杀后，首个会话请求约有一半会在它内部冷启动时丢失（实测 30 次丢 14 次）。若唤起时 `:search` 进程不在，1 秒后检查 Google App 是否在前台，不在则补发一次。不能更早：Google App 会拒绝间隔过短的连续唤起（两次 `onShow` 相隔 158ms 被拒，435ms 通过）。放开自启动权限不能解决这个问题。
  - 重绑 VIS（`switchImplementationIfNeeded`）必须在主线程执行。新建实现时会创建 `Handler`，在没有 Looper 的 Binder 线程（小爱桥接、设置页自测）上会抛异常，并留下已关闭一半的 `mImpl`，此后每次重绑都失败，直到重启。

### 2. 小爱全入口精准分流与体面退场（`HookPolicy` + `CircleToSearchHooker`）
- **基于真实 Intent 特征分流**：
  - 在小米 15 Ultra（HyperOS 4）上探测到小爱 `VoiceService` 同时承接小白条手势（`ACTION_ASSIST` + `voice_assist_start_from_key=double_click_and_long_click_fullscreen_gesture_line`）、蓝牙耳机（`com.xiaoai.ACTION_BLUETOOTH_START_VOICEASSIST`）、标准线控（`ACTION_VOICE_COMMAND`）和语音唤醒（`com.miui.voicetrigger.ACTION_VOICE_TRIGGER_START_VOICEASSIST`）。
  - `HookPolicy.classifyXiaoAiVoiceIntent()` 将小白条精准导向 **Circle to Search**，将蓝牙/线控/语音唤醒导向 **Gemini Overlay**（经由 `system_server` 授权桥接），内部保活/同步 Intent 保持原样放行。
  - 小爱 `onStartCommand` 去抖分支严格返回 `Service.START_NOT_STICKY`（绝不返回 `null` 触发基本类型 `int` 拆箱 NPE），触发失败时回退 `chain.proceed()`。
- **双层防设置回写与开机预热**：
  - 保护 `assistant`、`voice_interaction_service`、`voice_recognition_service`、`power_button_long_press` 以及 `Settings.System.long_press_power_launch_xiaoai`。
  - 同时在 `SettingsProvider`（当 `com.android.providers.settings` 载入 `system_server` 子 ClassLoader 时挂钩）与 `Settings$Secure.putStringForUser` 双层拦截；**严禁将 `chain.proceed()` 包在会重试的 `try/catch` 内**，避免吞掉或重复执行系统合法的 `SecurityException`。
  - 开机 15 秒后在后台线程做一次轻量 VIS 预热，降低重启后首次唤起延迟。

### 3. Google App 进程内 Pixel 完整伪装（适配 Android 17）
- **三层隔离伪装（仅作用于 `com.google.android.googlequicksearchbox`）**：
  1. **`Build.*` 7 个字段**（`MANUFACTURER / BRAND / MODEL / DEVICE / PRODUCT / HARDWARE / FINGERPRINT`）：针对 Android 17 对 `Field.accessFlags` 和 `Unsafe.objectFieldOffset(staticField)` 的双重限制，采用 `Field.getOffset()` + `sun.misc.Unsafe.putObject(declaringClass, offset, value)` 写入静态槽位，并回读校验真实成功数（`buildFields=7/7`）。
  2. **`SystemProperties.get` Hook**：拦截 `ro.product.*`、`ro.hardware`、`ro.build.fingerprint` 与选中机型配置保持一致。
  3. **`ApplicationPackageManager.hasSystemFeature` Hook**：独立开关注入 `PIXEL_EXPERIENCE`、`PIXEL_2023~2025_EXPERIENCE`、`GOOGLE_EXPERIENCE`、`NEXT_GENERATION_ASSISTANT`，解锁 Pixel 专属 Gemini 能力，完全不污染系统和其他应用。

### 4. libxposed API 102 热重载与跨进程通信设计
- **多进程热重载完备性（`HookEntry`）**：
  - `onHotReloading` 中主动清理后台 `HandlerThread` 与定时器，将进程身份、包名、`ClassLoader` 和 `SettingsProvider` 的子 `ClassLoader` 装入纯 JDK `HashMap`（避免自定义类跨热重载 ClassLoader 强转失败）交给 `SavedInstanceState`。
  - `onHotReloaded` 先 unhook 全部旧句柄，跳过 `BootClassLoader` 恢复目标 `ClassLoader`，再严格按当前进程（`system_server` / 小爱 / Google App）分别重装。
- **`XposedService` 生命周期与冻结进程适配**：
  - `XposedServiceHelper.registerListener()` 首次分发后会清空内部缓存；通过进程级单例 `XposedServiceBridge` 一次性注册并缓存 `XposedService`，确保 Activity 旋转或重开后依然能立刻拿到活跃服务。
  - HyperOS 墓碑（`GreezeManager`）常会冻结后台 Google App 进程；「一键热重载」加入 3 秒超时保护，避免 UI 按钮被冻结进程无限挂起，并清晰提示冻结进程将在下次唤醒时生效。
- **零 Hidden-API 限制的自测通道**：
  - 普通 App 进程（`targetSdk 36/37`）反射调用隐藏 AIDL 代理（如 `IContextualSearchManager$Stub.asInterface`）会被 Android 17 Hidden API 直接拒绝。
  - 模块设置页改用 100% 公开的 `IBinder.transact(0x5F474D49, ...)` 向 `voiceinteraction` 发送自测事务；`system_server` 侧在 `VoiceInteractionManagerServiceStub.onTransact` 中严格校验调用方 UID 属于本模块包名后，直接在 `system_server` 内部执行 Gemini 或 Circle to Search（通过 `CircleToSearchHooker.triggerFromSystemServer` 带 `BYPASS` 执行）。

### 5. MIUIX 规范 UI（`SettingsActivity.kt`）
- 采用 `top.yukonga.miuix.kmp:miuix-ui` + `miuix-preference`（与 `KonamikU` 同套 MIUIX 0.9.5 规范）：
  - `MiuixTheme` + `ThemeController` 跟随系统深浅色，配合 `WindowCompat.enableEdgeToEdge` 与自适应状态栏/导航栏图标色。
  - `Scaffold` + 折叠大标题 `TopAppBar` + `MiuixScrollBehavior` + `scrollEndHaptic()` + `overScrollVertical()` 联动拉伸大标题。
  - 顶部集成「状态与一键自检」卡片（LSPosed 连接态、作用域 3/3 检查、默认助手检查、Google App 版本、活跃注入进程数 + 一键热重载/测试 Gemini/测试圈搜）。
  - 使用标准 `SmallTitle` + `Card` + `SwitchPreference` + `WindowDropdownPreference` + `Slider` + `ArrowPreference` 分组承载全部配置项，并通过 `activity-alias` 支持隐藏桌面图标（始终保留 LSPosed 模块页入口），附带中英双语资源。

---

## 四、小米 15 Ultra（Android 17 / HyperOS 4）实机踩坑录

| 现象 | 实机定位根因 | 最终解法 |
|---|---|---|
| 原日志刷屏 30+ 条 `SecurityException: Package android does not belong to 10288` | `hookSettingsRewriteBlock` 把 `chain.proceed()` 放进 `try/catch` 并在 `catch` 中再次 `chain.proceed()`，反复吞掉并重试系统合法异常 | 所有 Hook 均将 `chain.proceed()` 移出 `try/catch`，仅包裹参数检查与改写逻辑 |
| 电源键一次长按在 2–11ms 内触发两次 `Gemini overlay launched` | 自定义 500ms 计时器与 MIUI 原生 `PowerKeyRule` 并发撞线 | `sendAssist()` 内加 800ms 锁保护去抖 + 同步置位 `sTimerFired` |
| `Build.*` 伪装静默失败 `0/7` | Android 17 封锁 `Field.accessFlags`，且 ART 的 `Unsafe.objectFieldOffset` 拒绝静态字段 | 通过 `Field.getOffset()` 获取静态槽位偏移，再用 `Unsafe.putObject(declaringClass, offset, value)` 写入，实测 `7/7` |
| 启动时报 `ClassNotFoundException: SettingsProvider` | `SettingsProvider` 运行在 `system_server` 内但归属 `com.android.providers.settings` 独立子 `ClassLoader` | 改为在 `onPackageLoaded` 监听 `com.android.providers.settings` 时挂钩，并纳入热重载状态保存 |
| App 内自测触发报 `hiddenapi ... api=blocked` | 非特权 App 进程反射调用隐藏 AIDL 代理被系统拦截 | 改为公开 `IBinder.transact(0x5F474D49)` 经由 `system_server` 认证桥接执行 |
| 「一键热重载」按钮卡住 28 秒 | Google App 进程被 HyperOS `GreezeManager` 冻结，直到下次唤醒才处理热重载回调 | 增加 3 秒超时兜底并给出清晰的冻结进程生效提示 |

---

## 五、后续演进方向（Roadmap）

1. **更多 Pixel 原生快捷场景**
   - 可选支持双击电源键或快捷设置瓷贴（Quick Settings Tile）直达 **Gemini Live** 实时语音对话。
   - 支持细粒度区分角落斜滑（Corner Swipe）与小白条长按手势。
2. **HyperOS 深度适配与兼容矩阵**
   - 持续跟踪 HyperOS 4 / Android 17 小版本对 `PhoneWindowManager`、`ShortCutActionsUtils` 和 `ContextualSearchManagerService` 的方法签名变更，必要时引入更健壮的特征匹配。
   - 探索对 `com.miui.voiceassistoverlay` / `com.miui.voiceassistProxy` 弹窗与引导的按需静默。
3. **体验与诊断完善**
   - 在 MIUIX 设置页补充实时日志查看/导出入口，便于非开发者用户一键反馈问题。
   - 完善 Release 签名与自动化 CI 发布流（对齐 JDK 21 + Android SDK 37.2 + Gradle 9.9.3）。
