# 反编译与实测证据

[MINDSETS.md](MINDSETS.md) 里的设计取舍以这里的内容为依据。只记录看到的东西，推断会标明。

## 样本

逐条分析的样本来自同一台小米 15 Ultra（`25019PNF3C`），系统 `OS4.0.5.0.XOACNXM`，Android 17。其他机型的核对见[第二节](#二其他机型的静态核对)。

| 文件 | 版本 | SHA-256 前 16 位 |
|---|---|---|
| `/system/framework/services.jar` | 随系统 | `8877274831a00791` |
| `/system_ext/framework/miui-services.jar` | 随系统 | `f97fa53dd821958b` |
| `SettingsProvider.apk` | 随系统 | `9b05e70c62bd85bd` |
| `framework-res.apk` | 随系统 | `f8c14ce659fb2f6a` |
| `com.miui.voiceassist`（小爱） | 8.2.100.12415 | `64a1c6bd9bfd71c9` |
| `com.miui.home`（桌面） | 8.01.03.344 | `809544c397b48eeb` |
| Google App | 17.84.16 | `c363be969e7d8fed` |

工具是 `jadx` 和 `dexdump`。下文代码是删减后的反编译结果，不是源码；行为有疑问时以 `dexdump` 的字节码为准。

---

## 一、反编译结果

### E1. 电源键长按都经过 `PowerKeyRule`

`miui-services.jar`，`com.android.server.input.shortcut.singlekeyrule.PowerKeyRule`，父类 `com.android.server.policy.MiuiSingleKeyRule`：

```java
protected void onMiuiLongPress(Object event, long eventTime) {
    if (!mIsKeyDown) return;
    ...
    if (supportMiuiLongPress()) {
        mWindowManagerPolicy.setPowerKeyHandled(true);
        triggered = triggerLongPress();
    }
    if (!triggered) mOriginalPowerKeyRuleBridge.onKeyGesture(event);  // 交给 AOSP 规则
}
protected boolean miuiSupportVeryLongPress() { return supportMiuiLongPress(); }
protected long getMiuiLongPressTimeoutMs() {
    return !supportMiuiLongPress() ? mGlobalActionKeyTimeout : mLongPressTimeout;
}
```

- `supportMiuiLongPress()` 要求电源键分配了长按功能（或支持引导），否则不启用超长按。
- `getVeryLongPressTimeoutMs()` 只在父类 `MiuiSingleKeyRule` 里，默认 3000 毫秒，其他按键的规则也继承它。
- 以上方法在 `PowerKeyRule` 里都没有重载。

### E2. 时长在每次按下时读取，长按后松手不算短按

`services.jar`，`com.android.server.policy.SingleKeyGestureDetector`：

- `interceptKeyDown` 在第一次按下时调用 `startLongPress` 和 `startVeryLongPress`，时长取自规则的 getter。
- `interceptKeyUp` 发现按住的时间达到长按时长，就只调用 `onLongPressKeyUp`，然后返回，不发送短按：

```java
if (eventTime >= mLastDownTime + mActiveRule.getLongPressTimeoutMs())
    mHandledByLongPress = mActiveRule.supportLongPress();
...
if (mHandledByLongPress) {
    mActiveRule.onLongPressKeyUp(event);
    ...
    return true;
}
```

`PowerKeyRule` 收到的 `onMiuiLongPressKeyUp` 不熄屏。所以锁屏唤起关闭时忽略长按，松手后屏幕不会熄灭，见 [M4](#m4-锁屏唤起关闭时长按后松手)。

### E3. `wasInteractiveOnGestureStart()` 的返回值与名字相反

`services.jar`，`com.android.server.policy.SingleKeyGestureEvent`：

```java
public boolean wasInteractiveOnGestureStart() { return this.mBeganFromNonInteractive; }
```

`mBeganFromNonInteractive` 由 `SingleKeyGestureDetector.interceptKey` 设为 `!interactive`，含义与字段名一致。

### E4. 启动小爱的入口

`miui-services.jar`，`com.miui.server.input.util.ShortCutActionsUtils`：

- `launchVoiceAssistant`、`launchXiaoaiScreenIdentification` 和 `launchXiaoaiMemorize` 都是新建 `ACTION_ASSIST` 的 Intent，在 `voice_assist_start_from_key` 里写入来源，再调用 `startForegroundServiceAsUser`。
- Intent 每次新建，发出后不再使用。

小爱的 `AndroidManifest.xml` 里，`com.xiaomi.voiceassistant.VoiceService` 是 `exported=true`，没有权限要求，声明了三个动作：`android.intent.action.ASSIST`、`com.xiaoai.ACTION_BLUETOOTH_START_VOICEASSIST` 和 `com.miui.voicetrigger.ACTION_VOICE_TRIGGER_START_VOICEASSIST`。任何应用都能启动它。

`VoiceService.onStartCommand` 正常处理时先调用 `setServiceForegroundSafe(this)`。如果在它之前拦下，前台服务就没有通知，后果见 [M1](#m1-在小爱进程内拦截会让它崩溃)。

`ActivityManagerService` 有两个返回 `ComponentName` 的 `startService`：7 个参数的是 Binder 入口，11 个参数的是内部实现。

### E5. 桌面的小白条手势

桌面是 Flutter 和 Rust 编译的原生库，没有可反编译的字节码。`libapp.so` 和 `libapp_launcher.so` 里只能看到字符串 `NavLongPress`、`hide_gesture_line` 和 `com.xiaomi.voiceassistant.VoiceService`，两者的关系是在真机上改设置观察到的。

这个版本长按小白条发出的来源是 `long_press_fullscreen_gesture_line`（真机日志）。小爱的代码里还有 `double_click_and_long_click_fullscreen_gesture_line` 等写法，所以模块按 `gesture_line` 匹配。

### E6. 经典导航键的主屏幕键

`miui-services.jar`，`HomeKeyRule` 和 `MiuiSingleKeyObserver`：

- 功能取自 `Settings.System` 的 `long_press_home_key`；为空或 `none` 时 `miuiSupportLongPress()` 返回 `false`，长按不起作用。
- 开机时 `setDefaultFunction(false)` 会把没有值的项写成默认功能；系统不支持该功能时才写回空值。

所以读到空值就是长按没有启用，不是“使用默认的小爱”。

### E7. 语音会话与 VIS 重绑

`services.jar`，`VoiceInteractionManagerService$VoiceInteractionManagerServiceStub`：

- `showSessionForActiveService` 在 `mImpl == null` 或服务被临时禁用时返回 `false`；其余情况返回 `mImpl.showSessionLocked(...)` 的结果。它持有 `synchronized (this)`，`mImpl` 由这把锁保护。
- `switchImplementationIfNeeded(true)` 先调用旧 `mImpl.shutdownLocked()`，再新建 `VoiceInteractionManagerServiceImpl`，最后替换 `mImpl`。
- `VoiceInteractionManagerServiceImpl` 有字段 `mDirectActionsHandler = new Handler(true)`，使用当前线程的 Looper，在没有 Looper 的 Binder 线程上会抛异常。此时旧的 `mImpl` 已经关闭，但还没有被替换。

### E8. 谁会改写默认助手

- `VoiceInteractionManagerServiceStub.RoleObserver` 创建时会执行一次 `onRoleHoldersChanged`，把 `assistant` 和 `voice_interaction_service` 写成 `android.app.role.ASSISTANT` 持有者的组件；没有持有者时写空字符串。
- 小爱的 `io0.k.removeVoiceInteractionService` 在小爱是当前服务时，把 `voice_interaction_service` 写成空字符串。

空字符串也可能是用户选了“无”，所以模块不拦截，只在自己唤起 Gemini 前检查。

### E9. `Settings.Secure` 的写入汇聚点

`SettingsProvider.apk`，`com.android.providers.settings.SettingsProvider`：

- 插入、删除、更新和重置都调用 `mutateSecureSetting`。它有两个重载，8 个参数的转给 9 个参数的。
- `onCreate()` 里执行 `ServiceManager.addService("settings", new SettingsService(this))`。它由 `SystemServer.startOtherServices` 里的 `installSystemProviders()` 触发，因此在 `startOtherServices` 返回后取 `settings` 服务不会得到 `null`。

### E10. 圈定即搜服务

- `framework-res.apk` 的 `config_defaultContextualSearchPackageName` 是空字符串。
- `SystemServer.startOtherServices` 用 `deviceHasConfigString` 检查这个资源，为空就不启动 `ContextualSearchManagerService`。
- `ContextualSearchManagerService.getContextualSearchPackageName()` 返回同一个资源；`enforcePermission` 要求 `ACCESS_CONTEXTUAL_SEARCH`，只有一个重载。
- `ContextualSearchManagerStub.startContextualSearch(int, ContextualSearchConfig)` 只有一个重载。

`jadx` 会把资源号 `0x010402d5` 显示成 `config_sensorUseStartedActivity`，这是它自带的资源表与小米系统不一致。对照 `framework-res.apk`，这个号就是 `config_defaultContextualSearchPackageName`。

### E11. 解冻 Google App

`miui-services.jar`，`com.miui.server.greeze.GreezeManagerService`：

```java
public void thawUidAsync(final int uid, int caller, final String reason) {
    mHandler.post(() -> {
        ... tryDelayFreeze(uid, 2000L, false);
        if (isUidFrozen(uid)) {
            thawUid(uid, 1000, reason);
            unProxyBinderAction(uid);
        }
    });
}
```

- 工作都在它自己的 Handler 上完成，调用方不等待。
- `triggerLaunchMode` 用参数 `(uid, 1000, "activity_start")` 调用它，模块使用相同的参数。

### E12. `getRunningAppProcesses()` 不会对 `system_server` 返回 `null`

`ProcessList.getRunningAppProcessesLOSP` 只在没有一个进程符合条件时返回 `null`。`system_server` 自己就在列表里，每一项的包名数组也总会填好。

### E13. `getPackagesForUid()` 不会返回空数组

`services.jar`，`com.android.server.pm.ComputerEngine.getPackagesForUidInternalBody`：没有符合条件的包时返回 `null`。共享 UID 的结果经过 `ArrayUtils.trimToSize`，长度为 0 时也返回 `null`。因此判断过 `null` 之后可以直接取 `packages[0]`。

### E14. 语音唤醒怎样启动小爱

`com.miui.voicetrigger` 10.0.23.0（`/product/app/VoiceTrigger/VoiceTrigger.apk`）：识别到唤醒词后，用 `startForegroundService` 发出 `ACTION_VOICE_TRIGGER_START_VOICEASSIST`。小爱声明支持时目标是 `PermissionVoiceService`，否则是 `VoiceService`。识别前的 `ACTION_PRE_WAKEUP_NOTIFY` 只是预热。语音唤醒的开关是 `global_voice_trigger_enabled`，由这个应用自己管理。

### E15. 小爱的其他功能也用 `ACTION_ASSIST`

`voice_assist_start_from_key` 是来源，`voice_assist_function_key` 是指定的功能。下面这些请求不是唤起助手，小爱收到后会记下当前屏幕或识屏：

| 来源 | 功能 | 触发方式 |
|---|---|---|
| `three_gesture_up` | 无 | 三指上滑，功能为“小爱记忆”（`launch_ai_memory`） |
| `click_mi_ai_key` | 无 | AI 键，功能为“小爱记忆” |
| `shortcut_key` | `xiaoai_memory_screen` | 长按快捷键（`ShortcutKeyRule`） |
| `two_gesture_long_press` | `start_screen_recognition` | 双指长按，小爱识屏 |

- 小爱 `VoiceService` 里，前三种来源都走 `triggerMemoryWithScreenshot`；`favorite_auto_sync` 也一样，但没有找到谁发出它。
- 新机型的 `ShortCutActionsUtils` 会换算 AI 键的来源：记忆一律用 `click_mi_ai_key`，唤起助手一律用 `long_press_mi_ai_key`，与实际按法无关。
- 长按主屏幕键同样带 `start_screen_recognition`，由小白条的三选一决定。
- 三指上滑和双指长按的功能存在 `Settings.System` 的 `three_gesture_up`、`two_gesture_long_press` 里。系统设置里没有这两个键，开关在小爱的设置里，名称是「三指上滑创建记忆」和「双指长按识屏」。
- 新机型只换算 AI 键的来源，三指上滑的来源不变。

### E16. 旧 AI 键按下和松开各发一次

`miui-services.jar`，`BaseMiuiPhoneWindowManager.interceptKeyBeforeQueueingInternal`：国行系统收到按键 689 时，按下和松开都会以来源 `ai_key` 启动小爱，`key_action` 是按键动作（0 为按下，1 为松开）。新的 AI 键是 690，走 `MiAiKeyRule`，没有这个问题。

---

## 二、其他机型的静态核对

从官方卡刷包里取出 `services.jar`、`miui-services.jar` 和 `SettingsProvider.apk`，检查模块用到的类、方法、字段和参数，再逐条比较关键方法的字节码。比较时忽略跳转地址、资源编号和匿名类编号。

- **范围**：91 个 HyperOS 4 包，覆盖 102 个机型名称，版本从 4.0.1.0 到 4.0.37.0。国行 59 个，国际版 31 个，印度版 1 个，全部是 Android 17。包括折叠屏，以及高通、联发科和玄戒平台。
- **结果**：91 个包都没有缺少或改动模块需要的方法和字段。电源键的四个方法、语音会话、圈定即搜、解冻、`startService` 和设置写入的字节码与 15 Ultra 相同。
- **样本确实不同**：`services.jar` 有 60 种，`miui-services.jar` 有 65 种。

和模块有关的代码里，只发现这些差异：

| 差异 | 涉及 | 影响 |
|---|---|---|
| 新的 AI 键规则 `MiAiKeyRuleV2`，可以自选功能 | 11 个包，如小米 18、REDMI Note 18 系列 | 来源会换算，见 [E15](#e15-小爱的其他功能也用-action_assist) |
| `MiAiKeyRule` 的版本检查和默认功能 | 多数包 | 不影响请求的格式 |
| `PowerKeyRule.triggerLongPress` 的引导条件 | 10 个包，如小米 18 Pro | 模块不调用它 |

桌面另外查了 10 个机型（低端、折叠屏和旗舰），都是同一套 Flutter 和 Rust 结构，都含有来源 `long_press_fullscreen_gesture_line`。

静态核对只说明代码还在、写法相同，不能代替真机测试。没有核对小爱和 Google App 在各机型上的版本。

---

## 三、真机测量

反编译看不出来、只能测的结果。测试方法是 ADB 注入按键和手势，样本不大，数字只作参考。

### M1. 在小爱进程内拦截会让它崩溃

早期版本在小爱的 `onStartCommand` 里拦截，约 30 秒后小爱因 `ForegroundServiceDidNotStartInTimeException` 崩溃。改为在 `ActivityManagerService.startService` 分流后没有再出现。

### M2. Google App 冷启动时会丢掉首个请求

| 场景 | 结果 |
|---|---|
| 所有进程被杀后唤起，不补发 | 30 次丢 14 次 |
| 按下后立刻杀进程，1 秒后补发，Debug 包 | 8 次全部弹出，其中 3 次靠补发 |
| 同上，Release 包 | 6 次全部弹出，其中 5 次靠补发 |

- 丢失时 `showSessionForActiveService` 仍返回 `true`。放开自启动权限没有改善。
- 两次请求相隔 158 毫秒时，第二次被 Google App 拒绝；相隔 435 毫秒时通过。
- 进程活着时也丢过一次。当时 Google App 已冻结 120 秒，原因没有查清，单独重现 3 次都正常。

### M3. 冻结的 Google App

冻结时直接请求会话，接口返回 `true`，界面不出现，表现为只有震动。先调用 [E11](#e11-解冻-google-app) 的 `thawUidAsync` 后能弹出。

### M4. 锁屏唤起关闭时，长按后松手

锁屏亮屏时按住 0.9、1.5 和 2.5 秒再松手，日志都是 `long press ignored: device locked`，屏幕保持亮着，与 [E2](#e2-时长在每次按下时读取长按后松手不算短按) 一致。同样条件下短按会熄屏。

### M5. 写入 `Build` 静态字段

Android 17 上，`Unsafe.objectFieldOffset` 拒绝静态字段，`Field.accessFlags` 也不能访问。改用 `Field.getOffset()` 取得偏移，再用 `Unsafe.putObject` 写入，7 个字段回读都正确（日志 `buildFields=7/7`）。

### M6. 应用进程不能反射调用隐藏的 AIDL

在设置页里反射 `IContextualSearchManager$Stub.asInterface`，系统报 `hiddenapi ... api=blocked`。`IBinder.transact` 是公开接口，不受影响。

### M7. 开机与首次解锁前

- 开机后 Hook 全部装上，`SettingsProvider` 的两个重载都挂上。
- 首次解锁前长按电源键：会话请求被拒绝，不死机、不重启；按住 3 秒多仍能打开电源菜单。

### M8. 首次安装后没有重启

LSPosed 服务可用，作用域也正确，但 `system_server` 没有加载模块。`XposedService.getRunningTargets()` 里没有状态正常的系统进程，设置页据此提示重启。

### M9. 「小爱同学」语音唤醒

- 对着手机说「小爱同学」，Gemini 没有弹出，日志里也没有任何小爱启动请求。当时语音唤醒是关闭的：`global_voice_trigger_enabled` 和 `voice_trigger_enabled` 都是 0，写入者是 `com.miui.voicetrigger`。
- 锁屏熄屏时用命令发出 E14 里的启动请求，模块接管并弹出了 Gemini。
- 开启语音唤醒后的真人测试还没有做。

### M10. 小爱的其他功能和旧 AI 键

用命令发出 [E15](#e15-小爱的其他功能也用-action_assist)、[E16](#e16-旧-ai-键按下和松开各发一次) 里的请求：

- 修复前，来源 `three_gesture_up` 会打开 Gemini。这台手机的设置是 `three_gesture_up=launch_ai_memory`。
- 修复后，`two_gesture_long_press` 加识屏功能会交还给小爱。用真实手势三指上滑，也由小爱响应。
- 加入选项后：三指上滑设为 Gemini 时弹出 Gemini；双指长按的三个选项分别打开 Gemini、圈定即搜和小爱识屏。两个手势的系统值改为 `none` 时，选项变灰。
- `ai_key` 按住 2.5 秒再松开：修复前请求了两次会话，修复后一次。
