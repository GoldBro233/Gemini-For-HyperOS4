# 设计取舍

记录这个模块为什么这样写，以及已知的不足，供改代码前参考。反编译和实测依据在 [EVIDENCES.md](EVIDENCES.md)，下文用 E（反编译）和 M（实测）加编号引用。

## 一、目标与范围

把国行 HyperOS 4 上打开小爱的几个入口改为打开 Gemini 或圈定即搜，并且能关掉、能恢复。

| 入口 | 行为 |
|---|---|
| 长按电源键 | Gemini；继续按住打开电源菜单，两个时长可调 |
| 长按小白条或主屏幕键 | Gemini（默认）、圈定即搜、系统默认，三选一 |
| 蓝牙耳机、线控、AI 键、语音唤醒 | Gemini，可以关闭 |

**只在一台小米 15 Ultra（Android 17，OS4.0.5.0）上测过。** 其他机型只做了静态核对：91 个 HyperOS 4 卡刷包里，模块依赖的系统方法都在，写法也相同（[核对结果](EVIDENCES.md#二其他机型的静态核对)）。这些包都是 Android 17，Android 15 和 16 没有核对。模块依赖系统的内部方法，系统更新后可能失效。

不做的事：

- 不修改小爱，也不向它的进程注入代码。
- 不提供看不懂该怎么选的开关，例如伪装机型。

## 二、结构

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

## 三、取舍

### 1. 电源键（`PowerKeyHook`）

- **改写系统规则，不自建计时器。** 早期版本自己计时，与系统的计时先后触发，一次长按会打开两次，时长也调不到 500 毫秒以上。系统每次按下都会读取时长（[E2](EVIDENCES.md#e2-时长在每次按下时读取长按后松手不算短按)），所以只改写 `PowerKeyRule` 的时长、长按、超长按和超长按的启用条件（[E1](EVIDENCES.md#e1-电源键长按都经过-powerkeyrule)）。组合键、连按和松手仍由系统处理。
- **超长按时长要按实例过滤。** 这个方法在父类里，其他按键也会走到。电源菜单时长的下限（2 秒）高于唤起时长的上限（1.5 秒），保证先出 Gemini。
- **直接读 `mBeganFromNonInteractive`**，因为对应的 getter 返回值与名字相反（[E3](EVIDENCES.md#e3-wasinteractiveongesturestart-的返回值与名字相反)）。
- **锁屏唤起关闭时直接忽略长按。** 松手不会熄屏（E2、[M4](EVIDENCES.md#m4-锁屏唤起关闭时长按后松手)），不需要额外处理。

### 2. 唤起 Gemini（`GeminiLauncher`）

- **只请求语音会话，不直接启动 Gemini 的 Activity。** 直接启动会与 Google App 自己打开的窗口冲突，导致窗口重建。
- **唤起前先解冻 Google App**，调用与系统启动应用时相同（[E11](EVIDENCES.md#e11-解冻-google-app)、[M3](EVIDENCES.md#m3-冻结的-google-app)）。
- **没出现就补发一次。** Google App 冷启动时经常丢掉第一个请求（[M2](EVIDENCES.md#m2-google-app-冷启动时会丢掉首个请求)）。进程不在时等 1 秒，在时等 0.5 秒；其间每 100 毫秒看一次，出现过或已经熄屏就不补发，避免关掉后又弹出来。这是绕过，不是根治。
- **重绑语音服务必须在主线程执行**，否则会留下已关闭的实例，以后每次重绑都失败（[E7](EVIDENCES.md#e7-语音会话与-vis-重绑)）。
- 唤起放在自己的 `HandlerThread` 上，不占用按键线程。

### 3. 小爱入口（`VoiceEntryHook`、`HookPolicy`）

- **在 `ActivityManagerService.startService` 分流**，此时小爱还没有启动。在小爱进程里拦截会让它崩溃（[E4](EVIDENCES.md#e4-启动小爱的入口)、[M1](EVIDENCES.md#m1-在小爱进程内拦截会让它崩溃)）。
- **只处理系统应用的请求**，因为小爱的服务是导出的，任何应用都能启动它。先检查调用方，再读取 Intent 的附加数据。
- **唤起放到后台线程**，调用方不等待。唤起失败时，用原调用方的身份补上原来的请求，回到小爱。
- **每个入口只看自己的开关。** 小白条和主屏幕键看三选一，双指长按和三指上滑各看自己的选项，其余看语音入口开关；来自电源键的请求交还给小爱。
- **默认只替换“唤起助手”。** 小爱记忆、识屏等功能也走同一个入口，默认都交还给小爱。双指长按和三指上滑由用户选择是否接管，其余的不提供选项（[E15](EVIDENCES.md#e15-小爱的其他功能也用-action_assist)）。
- **忽略松开按键的请求。** 旧 AI 键按下和松开各发一次，否则按住超过防抖时间会弹两次（[E16](EVIDENCES.md#e16-旧-ai-键按下和松开各发一次)）。
- **接不到的入口要说明原因。** 小白条被隐藏，或系统、小爱没有把手势交给小爱时，设置页把选项变灰（[E5](EVIDENCES.md#e5-桌面的小白条手势)、[E6](EVIDENCES.md#e6-经典导航键的主屏幕键)）。

### 4. 默认助手（`ConfigSync`）

- **改动前先备份**到 `/data/system/geminimi_original_settings.json`，共 5 项。不存在 `Settings` 表里，因为其他应用能读到。
- **恢复时只改仍等于模块写入值的项**，不覆盖用户后来的选择。直接停用或卸载模块不会触发恢复，要先关闭「启用模块」。
- **只在 `SettingsProvider` 一层防止改回小爱**，所有写入都经过那里（[E9](EVIDENCES.md#e9-settingssecure-的写入汇聚点)）。清空默认助手不拦截，因为可能是用户选了“无”（[E8](EVIDENCES.md#e8-谁会改写默认助手)）。
- Hook 里的 `chain.proceed()` 不放进会重试的 `try/catch`，否则会吞掉或重复执行系统正常抛出的 `SecurityException`。

### 5. 圈定即搜（`CircleToSearchHooker`）

- 国行系统没有配置搜索提供方，因此不启动这个服务。模块让它启动，并指向 Google App（[E10](EVIDENCES.md#e10-圈定即搜服务)）。
- 是否启动服务只在开机时判断一次，所以这一处不受开关影响。
- 绕过 `ACCESS_CONTEXTUAL_SEARCH` 检查时，只放行 root、系统、桌面、SystemUI 和 Google App；其他应用仍走系统原来的权限检查。
- Google App 只在 Pixel 上提供这个功能，所以在它的进程里伪装成 Pixel 9 Pro（[M5](EVIDENCES.md#m5-写入-build-静态字段)）。`Build` 的值每个进程只读一次，切换开关时要结束 Google App 的进程。

### 6. 热重载与设置页

- 热重载前后的类来自不同的类加载器，状态只用 JDK 自带的类型传递。
- 设置页通过公开的 `IBinder.transact` 请求自测，`system_server` 检查调用方是模块自己后才执行（[M6](EVIDENCES.md#m6-应用进程不能反射调用隐藏的-aidl)）。
- Google App 被冻结时不会响应热重载，设置页等 3 秒就结束，它下次唤醒时再生效。
- 状态卡只说结论和处理办法。它检查作用域、Google App、默认助手，以及 `system_server` 是否已加载模块（[M8](EVIDENCES.md#m8-首次安装后没有重启)）。

## 四、已知不足

- 系统预装的应用都算系统应用，也能通过小爱入口打开 Gemini。收紧可能影响耳机入口，暂时没有改。
- 语音服务没有就绪时需要重绑，最长等 800 毫秒。模块自己的入口在后台线程等；其他应用直接请求语音会话时，会占用它的 Binder 线程。
- 冷启动时的补发依赖等待时间，手机很慢时可能不够，也可能多发一次。
- 分屏、小窗、手机分身和多用户没有测过。
- 真实蓝牙耳机没有测过，目前只用命令模拟。完整的待测项见 [TODO.md](TODO.md)。

## 五、可能要做的事

没有排期，需要时再做：

- 双击电源键或快捷设置磁贴打开 Gemini Live。
- 在 HyperOS 更新后重新做一次[静态核对](EVIDENCES.md#二其他机型的静态核对)。
