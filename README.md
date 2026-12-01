# AI Browser

AI Browser 是一款基于 Android 系统 WebView 的轻量浏览器，核心方向是：

- 复用系统浏览器内核，控制安装体积与维护成本。
- 使用结构化规则自动浏览网页、提取内容或执行其他受控动作。
- 通过应用内悬浮球开启、暂停自动托管。
- App 进入后台后，尽力保持页面和自动化任务继续运行。
- 通过 `ModelRuntime` 隔离本地模型实现，逐步引入端侧智能能力。
- 用户可在设置中选择 ML Kit 目标语种和管理离线模型，并从更多工具为当前 Tab 开启持续网页翻译；推理在设备上完成。

项目当前处于 **MVP 核心闭环已落地、首个公开测试 Release 准备中** 阶段。代码已是功能候选版，但对外发布结论仍是 **NO-GO**：本地正式签名脚本已建立，GitHub 自动发布仍暂停，项目授权、最小设备矩阵和签名候选包覆盖安装验收尚未闭环。

## 1. 产品原则

### 1.1 小巧

- 使用 `android.webkit.WebView`，不内置 Chromium。
- 使用 XML Views，不引入 Compose。
- 当前不引入 Room、OkHttp 或完整 LLM Runtime。
- Release 开启 R8 与资源压缩。

### 1.2 本地优先

- 浏览数据、规则和执行检查点保存在本地 SQLite。
- 首版本地意图模型从 APK assets 加载，不上传页面内容。
- 远程订阅只提供规则目录，不允许下发任意 JavaScript。

### 1.3 用户可控

- 自动托管必须由用户在前台主动开启。
- 前台服务通过持续通知说明后台任务状态。
- 通知提供“暂停托管”和“返回浏览器”。
- 悬浮球只显示在浏览器页面内，不申请系统悬浮窗权限。

### 1.4 平台边界透明

后台运行采用 best-effort 语义：前台服务和专用进程可以提高存活概率，但不能绕过 Android/OEM 的进程回收、后台节流和低内存策略，也不承诺页面永不暂停。

## 2. 当前进度

状态定义：

- ✅ 已实现并完成构建验证
- 🟡 已有骨架或方向，仍需补齐
- ⏳ 尚未实现
- ⚠️ 需要产品决策或真机验证

| 领域 | 状态 | 当前结果 | 下一步 |
|---|---:|---|---|
| 基础浏览器 | ✅ | 地址输入、HTTP(S) 导航、Via 风格地址栏底部细进度线、返回导航、安全浏览、最多 8 个常驻 Tab | 增加网页文件选择和 SSL 错误 UX；摄像头、麦克风、定位不在当前范围 |
| 文件下载 | ✅ | WebView 下载弹窗支持 SAF 应用内 HTTPS 下载、第三方应用和复制链接；应用内下载可配置 1–4 个并发连接（默认 2），仅在强 ETag、Range 和长度稳定时分片，否则安全回退单连接 | 增加可见进度/主动取消、长期后台下载与真实站点矩阵 |
| 外部 App 跳转 | ✅ | `mailto:`、`tel:`、`intent:` 等只接受当前可见 Tab 的用户手势并每次确认；任一新请求立即替换旧请求，旧参数不能再被确认；危险 Intent 字段不透传 | 真机覆盖邮件、电话、地图和无处理器场景 |
| 浏览数据清理 | ✅ | 设置页可分项或全部清除 Cookie、缓存、WebStorage 和历史；二次确认；清历史会暂停自动化、将所有 Tab 持久化并重置到当前首页，再次清空后退栈 | 破坏性真机验收前使用专门测试账号，确认多站点登录态与厂商 WebView 差异 |
| JSON 数据导入导出 | ✅ | “隐私与数据”可覆盖恢复打开的分组/Tab、收藏树、搜索引擎与应用设置；明文 Cookie 仅在 WebView 支持完整属性读取时导出，并按分组/共享 Profile 能力恢复 | 补充真机 WebView 能力矩阵；备份不包含 SAF 下载目录、本地图标路径、缓存、历史、下载任务或翻译模型文件 |
| 主题与调色板 | ✅ | 设置页提供靛蓝、橙色、翡翠、紫罗兰、玫红、青色六套主色；统一驱动原生控件、进度线、Tab 选中态与内置首页 | 未来可增加深色表面色系与自定义颜色输入 |
| User-Agent 与 PC 模式 | ✅ | 默认使用系统 WebView 移动 UA；设置页可分别定义移动/PC UA，更多菜单可按 Tab 切换桌面版网站 | 补充基于站点的 PC 模式记忆策略 |
| 英文网页翻译 | ⚠️ | 设置页可选择 ML Kit 支持的目标语种并下载/删除模型；语种目录内建在应用中，模型操作和翻译仅在用户显式触发后按需启动 `:translation` 进程；更多菜单的 Tab 级开关覆盖刷新、SPA 换页和动态 DOM，后台 Tab 不自动调用；页面正文不持久化 | 继续验证首次显式触发前无翻译进程、各目标语种首次下载、断网复用、DOM 高频更新和更多 OEM/System WebView 组合；正式发布前复核 Google 归因素材 |
| 内置首页与收藏 | ✅ | 没有已保存 Tab 时的冷启动和新建 Tab 打开简洁受控 HTML 首页；已有会话冷启动恢复各 Tab 最后目标 URL；无收藏时完整隐藏收藏区域并仅将搜索框垂直居中，有收藏时按可用高度上移搜索区并保留自然滚动；默认引擎由应用级设置提供；响应式 3–4 列快捷收藏；“更多 -> 收藏”弹出可搜索列表 | 补充收藏排序、文件夹和导入/导出 |
| 搜索引擎管理 | ✅ | 设置页与 HTML 首页都可进入紧凑列表管理页；支持新增、编辑、删除、长按拖拽排序和通过读屏操作上移/下移，并校验 HTTP(S) URL 与 `{query}` 占位符；默认搜索引擎由用户显式选择 | 增加导入/导出 |
| 搜索引擎快速切换 | ✅ | 匹配搜索模板时，地址栏显示 query 而非冗长搜索 URL；未编辑时刷新、编辑后重新搜索、输入绝对 HTTP(S) 时前往；底部候选可滚动切换引擎，普通页隐藏并恢复工具栏分割线 | 增加搜索结果垂直类型和自定义匹配策略；补充设备键盘与 TalkBack 验收 |
| 应用内悬浮球 | ✅ | 可拖动；菜单收敛为当前页唯一规则开关，NodeLoc 运行时可查看带数量的实时后续队列；无匹配时显示“暂无可用规则”，不申请 `SYSTEM_ALERT_WINDOW` | 真机验证多 Tab 状态提示与触摸行为 |
| 后台托管 | ✅ | `BrowserActivity` 和服务运行于 `:web` 进程，持续通知、`START_STICKY`；同一进程切后台后继续运行，进程被系统终止或冷启动后活动任务全部为关闭状态，不从磁盘恢复任务 | 进行真机锁屏、熄屏、低内存和 OEM 矩阵测试 |
| 状态型 PiP 小窗 | ✅ | 自动化运行时可打开独立 16:9 系统画中画，只展示任务、阶段和脱敏进度；悬浮球“自动化控制”中可选择仅在 PiP 可见时保持屏幕常亮，默认关闭 | API 36 已验收开/关两种 Window flag、任务结束释放与任务解耦；继续验证真机屏幕超时和不同 OEM PiP 生命周期 |
| 网络失效保护 | ✅ | 应用级默认网络监听要求 `INTERNET + VALIDATED`；断网或网络被系统阻断时暂停全部规则会话并停止自动浏览/签到/滚动回调，恢复网络后不自动续跑 | 在 API 26、33/34 和真机补充 Wi-Fi/移动网络切换及门户网络矩阵 |
| NodeLoc 自动浏览 | ✅ | 本地 JSON 配置、DOM 候选抽取、端侧线性排序、等级限制页跳过、停留/滚动/刷新状态机；页尾 New & Unread Topics 经同一模型去重后追加队尾；Red Envelope 中性回复仍属于当前主题任务 | 增加签名云端配置源、更多站点 adapter 和长时压测 |
| NodeLoc 每日签到 | ✅ | 设置页独立入口；选择目标分组后只执行一次，已签到不点击，任意终态自动关闭；与同组当前主题任务串行，不复制 Cookie，不提供 10/15 分钟兜底或自动重试 | 完成真实 NodeLoc 登录签到、通知权限与进程/网络生命周期设备验收 |
| 自动化规则 | ✅ | `wait`、`click`、`input`、`navigate`、`extractText`；规则管理页按网站分组并可逐条启停 | 增加条件、重试、超时、断言和结构化输出 |
| 执行恢复 | 🟡 | 当前只在 `:web` 进程内保存活动 `AutomationSession`；通知可暂停全部会话，进程被终止或冷启动后不恢复任务、队列、进度和开关 | 评估是否需要未来增加显式的用户确认后恢复流程 |
| 规则订阅 | ✅ | HTTPS 下载、RSA 签名验证、版本保护、大小限制；再同步保留用户的单规则开关 | 增加订阅级启停、删除、手动回滚和订阅详情页 |
| 插件平台 | 🟡 | 已建立数据包式 manifest/catalog、能力/资源类型、assets 路径限制、SHA-256 完整性和不可变 Registry；不加载 Dex/JAR/任意 JS | 迁移 NodeLoc 自动浏览，再增加验签远程目录与回滚 |
| 广告屏蔽 | ✅ | 设置页可主动启用内置基础过滤插件，默认关闭；拦截已知 HTTPS 广告 host 子资源，并以站点限定的 class selector 隐藏 NodeLoc 原生推广容器；主文档和校验失败均放行 | 增加当前站点例外、Service Worker 拦截、更完整规则集和命中统计 |
| 本地 AI | 🟡 | 当前推理仍为 `ModelRuntime` 线性分类；已增加受严格校验的 Qwen GGUF assets 目录、`country.is` 中国备选源路由，以及私有目录下载/大小与 SHA-256 校验/原子安装的数据层 | 接入显式下载 UI 和组合根，实现 llama.cpp runtime、结构化候选协议和设备性能评估 |
| 密码与登录态 | 🟡 | 支持 `MULTI_PROFILE` 时同一标签分组共享 Cookie/登录态、不同分组隔离；不支持时所有分组归一到同一系统 WebView 数据边界并串行执行；没有自建密码库 | 验证系统 Autofill、多密码管理器与不同 WebView 版本的 Profile 清理行为 |
| 多 Tab | ✅ | 采用焦点方案 A；标签可拖动排序、创建/重命名隔离分组，跨组只移动网址并使用目标分组登录态 | 真机验证 `focus/blur`、输入法、同站多 Profile 登录与组销毁矩阵 |
| 多语言 | ✅ | 设置页首项可选择跟随系统、简体中文或 English；偏好跨进程重启保持，默认中文与完整英文资源各 785 个 key，动态首页、自动浏览状态和 PiP 文案已资源化 | API 36 已完成中英文与 320dp/1.3× 字体 smoke；继续覆盖 API 26、33/34 和更多系统语言回退，无障碍暂不在当前范围 |
| 设备验证 | 🟡 | Android 16/API 36 模拟器已完成 NodeLoc 人工验收；既有 1 项不清数据的 instrumentation smoke 覆盖冷启动、本地首页、Tab 创建/关闭和设置入口，新增 2 项隔离 WebView A/B 用例覆盖首页无收藏/有收藏与极短视口布局 | 覆盖 API 26、API 33/34 通知分支、至少一台真机和主流 OEM |
| 发布流程 | 🟡 | Debug 和 R8 Release 均可构建；`v*` Tag 流水线已有测试、Lint、签名、校验和 Release 上传脚本 | 完成 R0-01–R0-07：对外可访问性、正式签名 Secrets、通知权限状态机、隐私/测试文档、设备矩阵与签名候选包验收 |

### 2.1 首个公开测试 Release 评估

当前核心功能完成度约 85%，但“外部用户可找到、可安全安装、可理解边界、可反馈问题”的发布准备度约 65%。预估还需 **2–4 个工程日 + 1–2 天真机/长时观察**，前提是正式签名和真机可用，且验证中不出现新阻塞缺陷。

已确认的 P0 工作包为：发布身份/渠道、正式签名、Android 13+ 通知拒绝状态机、隐私/授权/测试文档、最小设备矩阵、外部反馈通道以及签名候选包验收。其中通知权限状态机和首批外部文档已落地，自动发布任务暂停。任务 ID、依赖、完成定义、工时与 Go/No-Go 表见 [docs/release-readiness-v0.1.0.md](docs/release-readiness-v0.1.0.md)。

## 3. 已确认的后台方案

后台运行采用此前确认的“方案 B：WebView 专用进程 + 前台服务尽力保活”。它与第 4 节的 **Tab 焦点方案 A/B** 是两个不同决策维度。

```text
Android :web process
├── BrowserActivity / SettingsActivity
├── AutomationMiniWindowActivity（独立状态型 PiP，不持有 WebView）
├── RuleManagementActivity / SearchEngineManagementActivity
│   ├── TabSessionManager
│   │   ├── retained WebView × N
│   │   └── WebAutomationEngine × N
│   └── 应用内悬浮球
└── AutomationKeepAliveService
    ├── 持续通知
    ├── 暂停托管
    └── 返回浏览器

用户显式触发后的 :translation 进程
└── TranslationProcessService
    ├── ML Kit 模型管理器
    └── 按 AIDL 客户端 id 隔离的 Translator 实例
```

`AppGraph` 只构造惰性 AIDL 客户端，不会因为浏览器、设置页或语种选择器启动翻译进程。用户点击模型下载/删除，或为当前 Tab 开启网页翻译后，第一次 AIDL 调用才会绑定非导出的 `TranslationProcessService`。ML Kit 初始化 Provider 与该服务均限定在 `:translation`，模型文件仍由 SDK 保存到应用私有存储。

Activity 进入后台时，当前实现不会调用：

```kotlin
webView.onPause()
WebView.pauseTimers()
webView.destroy()
```

活动规则步骤、队列、进度和开关只保存在 `:web` 进程内存中。切到后台时，只要进程仍存活，WebView 与自动化任务继续运行；如果进程被系统终止或应用冷启动，服务不会从 Intent、数据库或旧快照恢复，所有活动任务均回到 `OFF`，用户必须重新开启。

该设计保证的是“同进程后台尽力连续”，不保证进程终止后的任务恢复。规则启用状态、订阅、PiP 常亮偏好、红包防重记录和签到历史等配置/安全账本仍按各自仓储持久化，但不包含正在执行的任务状态。

### 3.1 状态型 PiP 与桌面组件

PiP 采用独立 Activity，不把浏览器页面缩进小窗，也不复制 WebView。`AutomationTaskStatusPublisher` 汇总自动浏览和结构化规则会话，把脱敏快照写入 `AutomationTaskStatusRepository`；PiP 和桌面组件都只依赖稳定的领域读取端口：

```kotlin
interface AutomationTaskStatusReader {
    fun readOverview(): AutomationTaskOverview
}

overview.primaryTask()             // 2×1 Widget / PiP 的主任务
overview.tasksForCapacity(maxItems) // 更大 Widget 的多任务裁剪
```

`schemaVersion=1` 的快照包含任务类型、阶段、显示名、完成数/总数/跳过数、单调计时事实和供 PiP 使用的单行状态文案，不包含 Cookie、URL、帖子正文、表单内容或网页源码。Widget Projection 进一步排除单行状态文案，桌面不显示当前帖子标题。快照只存在于 `:web` 进程内存中的 `InMemory/AtomicReference` 读取端口，不写入数据库或 `SharedPreferences`。`AutomationStatusWidgetProvider` 与浏览器声明为同一个 `:web` 进程；`AutomationWidgetUpdater` 监听同一个 Publisher，在任务状态变化时批量刷新已添加组件，不轮询 WebView 或网络。进程被终止或冷启动后，Publisher 从空快照开始，PiP/Widget 不显示旧任务状态；切后台但进程仍存活时，现有展示可继续更新。

桌面长按进入系统组件选择器，选择 `AI Browser → 自动浏览状态` 即可添加。默认 2×1 尺寸展示主任务、阶段、完成/跳过计数和确定性进度条；宽度达到 180dp 时增加本次运行时长，达到 250dp 时再增加当前步骤倒计时。宽度至少 180dp 且高度达到 160dp 时展示两项任务，高度达到 205dp 时最多展示三项，其余任务折叠为数量。系统 Launcher 使用 `Chronometer` 自行刷新运行时间与倒计时，应用不会每秒重建 RemoteViews。卡片主体返回浏览器，当前进程内存在新鲜任务时显示“暂停全部”；超过 15 分钟的进程内快照只标记“状态可能已过期”并隐藏暂停。应用进程被终止或冷启动后，旧 Widget/PiP 快照不保留，也不会误报任务仍在运行。

PiP 参数内已配置“暂停托管”和“返回浏览器”两个 `RemoteAction`，持续通知仍提供相同兜底操作。系统关闭 PiP 只销毁状态 Activity，不停止自动化；任务全部结束时小窗自动关闭。

悬浮球“自动化控制”中的“画中画时保持屏幕常亮”可选择是否保持屏幕常亮，默认关闭。该偏好通过独立仓储保存；只有“用户已开启、`AutomationMiniWindowActivity` 处于 `started`、系统已确认进入 PiP”同时成立时，Activity 才设置 `FLAG_KEEP_SCREEN_ON`。开关关闭、退出 PiP、`onStop`、`onDestroy` 或任务结束导致 Activity 关闭都会清除 flag。普通浏览器页面、无 PiP 的后台任务和桌面组件不受影响，Manifest 不增加 `WAKE_LOCK` 权限；电源键仍可正常锁屏。

## 4. 多 Tab：已采用焦点方案 A

### 4.1 用户目标

- 支持多个同时存在的网页 Tab。
- 切换 Tab 时，不希望触发网页 JavaScript 的 `window.onfocus`。
- 所有 Tab 都尽量继续运行 JavaScript、网络任务和自动化规则。

### 4.2 Android/WebView 约束

同一个 Android View 树中只有一个 View 能拥有真实输入焦点，因此多个 WebView 无法同时满足：

```javascript
document.hasFocus() === true
```

“所有页面持续挂载并保持可见语义”和“所有页面同时拥有真实输入焦点”不是同一件事。

### 4.3 已实现：Retained WebViews

当前使用一个 `FrameLayout` 保存所有 WebView：

```text
BrowserActivity
└── TabSessionManager
    ├── BrowserTab A
    │   ├── WebView A
    │   └── WebAutomationEngine A
    ├── BrowserTab B
    │   ├── WebView B
    │   └── WebAutomationEngine B
    └── BrowserTab C
        ├── WebView C
        └── WebAutomationEngine C
```

切换 Tab 时：

- 所有 WebView 始终附着在 Window 中。
- 所有 WebView 保持 `View.VISIBLE`。
- 使用 `alpha = 0/1` 控制显示，不使用 `GONE/INVISIBLE`。
- 不调用 `onPause()`、`pauseTimers()` 或 `destroy()`。
- 切换动作不调用新 WebView 的 `requestFocus()`。
- 只有当前 Tab 接收触摸和无障碍事件。
- 用户真正触摸输入框时，才允许 Android 转移输入焦点。

这样实现了方案 A 的产品语义：**应用切换 Tab 的代码不会主动触发焦点转移**，但不能保证所有网站、WebView 版本和 Android 设备上绝不产生 `focus/blur`；最终行为仍需真机页面探针验证，也不能让所有页面同时拥有真实输入焦点。

### 4.4 方案 B 扩展点：保留但不启用

另一个方案是在 document-start 注入脚本，覆盖或拦截：

- `window.onfocus/onblur`
- `document.hasFocus()`
- `document.hidden`
- `document.visibilityState`
- `visibilitychange`

`TabFocusStrategy` 隔离了 Tab 展示/焦点策略。当前注入的是 `RetainedWebViewFocusStrategy`，未安装任何 document-start 脚本，也没有覆盖 Web API。未来若产品明确接受风险，可新增独立的方案 B 实现，而无需改写 `TabSessionManager`。

方案 B 会改变 Web 标准语义，可能影响登录、支付、验证码、视频、广告、安全检测和页面资源管理，因此不得通过普通配置误开启；启用前需要独立的安全评审、站点兼容测试和明确的产品确认。

### 4.5 当前落地结果

1. XML 中的单 WebView 已替换为 `tab_host: FrameLayout`；网址栏独占顶部整行，Tab 数量与浏览工具位于底部。普通页输入与当前 HTTP(S) URL 等价时显示“刷新”；搜索结果页显示 query，未编辑时刷新、编辑后使用当前引擎搜索、输入绝对 HTTP(S) 时前往、空输入时禁用。按钮和 IME 共用同一动作策略。
2. `BrowserTab`、`BrowserTabGroupRecord`、`BrowserTabRepository`、`TabSessionManager` 与 Tab/分组 UI 已完成；面板按分组显示标签，支持长按拖动排序、跨组移动与分组重命名。每个分组的 Header 提供指定分组的“新建标签”入口，底部只保留全局“新建分组”。
3. 每个 Tab 拥有独立 `WebAutomationEngine`；活动 `AutomationSession` 与执行检查点只在进程内存中保留，不写入 `automation_session` 或其他持久化快照。
4. Tab 的 URL、标题、顺序和当前选中状态保存到本地 SQLite；主框架导航开始时先保存目标 URL，连接失败或尚未完成加载也可在冷启动后恢复，页面完成时再更新标题和最终重定向 URL。WebView 历史与滚动位置当前仅随进程内 WebView 保留，进程终止后不承诺恢复。
5. 悬浮球暂停当前 Tab；持续通知中的“暂停托管”暂停全部活动 Tab。
6. 前台通知显示正在托管的 Tab 数量；进程终止或冷启动后不会显示等待恢复的旧任务。
7. 常驻 Tab 上限为 8，达到上限时明确提示，不静默回收。
8. 关闭 Tab 会暂停该 Tab 的托管会话并销毁对应 WebView；Activity 生命周期结束时才统一销毁其余 WebView。

### 4.6 标签分组与登录态隔离

- 用户只看到“分组”。设备支持 `MULTI_PROFILE` 时，每个分组映射到一个 AndroidX WebKit named Profile，同组 Tab 共享 Cookie、WebStorage 和登录态，不同组隔离；设备不支持时，所有分组归一到同一 boundary key，共享系统 WebView 数据，并按共享 Profile 串行执行自动化。
- 每个分组 Header 中的“新建标签”会显式使用该分组 ID，不依赖当前 active group；新 Tab 打开已配置首页、成为当前 Tab 并关闭标签面板。“新建分组”只创建空分组；未使用的空分组在关闭面板时自动丢弃。
- 同组拖动只重排序。跨组拖动会销毁原 WebView，在目标 Profile 内用同一 URL/标题/PC 模式重建；不复制 Cookie、登录态、DOM Storage、页面历史或滚动位置。
- 跨组前提示“仅移动网址，并使用目标分组的登录状态。”；只有勾选“不再提示”并确认移动才持久化，设置页可恢复。
- 最后一个 Tab 离开后，分组立即从 UI/数据库销毁，并在最后 WebView 仍可用时请求清除 Cookie、WebStorage、定位授权和缓存。部分 Chromium WebView 不允许同进程删除已加载 Profile，因此 Profile 名会被 tombstone，下次冷启动在创建任何 WebView 前完成物理删除。支持 `MULTI_PROFILE` 时分组 ID 不复用，不会与同站的其他分组数据混合；不支持时只能清理共享 boundary，不能宣称分组数据隔离。
- 若设备 System WebView 不支持 `MULTI_PROFILE`，设置和标签管理界面必须明确提示“分组共享网站数据，自动化任务按共享 Profile 串行”，而不是伪装成已隔离；仍不复制 Cookie。

## 5. 内置 HTML 首页、搜索与收藏

### 5.1 交互语义

- 首次安装、没有已保存 Tab，或新建 Tab 时，App 会打开 APK assets 中的内置 HTML 首页；已有 Tab 的冷启动按各自最后目标 URL 恢复，不会被首页覆盖。
- 首页使用内部 HTTPS 来源 `https://appassets.androidplatform.net/assets/home/index.html` 加载，不开放 `file://` 访问，不注入 JavaScript Bridge；视觉采用白底、上移并放大的 `88px × 68px / 42px` 品牌标记、圆角搜索框和轻量快捷收藏，不再显示大标题、说明文案与大尺寸 Card。
- 快速搜索框水平居中，首页不再显示搜索引擎下拉框；搜索框保持 `40px` 紧凑外壳高度，并采用 `22px` 明显圆角，只保留输入区和右侧无背景搜索图标。搜索图标位于 `48px × 100%` 的透明尾部操作区，右侧 `21px` 内圆角与父边框连续，取消独立圆形填充和右侧断层，并以主题主色/按压色呈现。搜索时将输入编码后替换默认引擎模板的 `{query}`；默认引擎 ID 由应用级 `SearchEngineSelectionRepository` 保存并经安全 JSON token 注入首页，跨标签分组共享，不依赖会随 WebView Profile 分叉的 `localStorage`。无精确默认引擎时禁用搜索，不按列表顺序回退到首项；列表为空时显示本地化原因并禁用搜索。
- 无收藏时，收藏区域从 DOM 布局中完整隐藏且不显示“暂无收藏”等提示；仅搜索框自身位于视口垂直中心，品牌标记保持在其上方 `28px`（品牌标记为 `88px × 68px`），不会与搜索框作为一个整体参与居中。极矮视口（低于 `314px`）回退为自然流，避免品牌、搜索框和搜索状态提示互相覆盖。
- 有收藏时，收藏区域位于搜索框下方并保留 `34px` 间距，以轻量快捷入口展示本地网站图标和单行标题；无可用图标时显示标题首字母。常规宽度每行 4 个、小屏每行 3 个，卡片最小高度分别为 `92px`/`88px`。当收藏内容在底部安全区 `24px` 内可容纳时，搜索框仍保持垂直居中；发生溢出时按溢出量逐步上移，搜索位置最低钳位到 `120px`。到达钳位后，收藏 section 自身启用内部纵向滚动，最大可视高度为 `V - 218px`，不把滚动责任转移给页面；低于 `314px` 的自然流回退除外。
- 底部工具栏固定为“后退、前进、首页、Tab 数量、更多”。Tab 数量使用居中的 24dp 圆角矩形描边，数字和边框均使用与相邻图标一致的中性前景色，不随主题主色变化；同时保留完整五等分触控区域。“更多”使用带遮罩的圆角底部弹层，两行五列收纳收藏列表、添加/编辑收藏、刷新、分享、设置、新建/关闭 Tab、网站规则、搜索引擎和退出，网格下方提供当前 Tab 的“桌面版网站”开关。十个菜单图标继续使用 26dp 占位，并通过菜单专用 VectorDrawable 把可见图形统一到约 18dp；Drawable 画布与文字的资源间距为 `6dp`，加上画布底部约 `4–5dp` 的透明留白后，可见图形到文字约为 `10–12dp`。图文组合使用 `text_primary` 中性前景色居中呈现。“关闭当前 Tab”已收敛为“关闭 Tab / Close tab”，避免窄列下不必要换行。其中刷新图标保留用户提供的 1024 viewport 两段实心路径与顺时针 90° 方向，但菜单专用资源独立缩小，地址栏刷新尺寸不受影响；设置继续使用居中的平顶正六边形与同心圆。菜单底部使用 `ic_down_arrow` 的 48dp 全宽 `ImageButton` 收起入口，不再用文本字符模拟箭头；20dp 图标画布居中缩放，并提供“收起更多菜单 / Collapse more menu”无障碍语义。图标归一与收起入口均不改变菜单业务行为。
- Tab 切换面板只覆盖网页区域，顶部地址栏和底部工具栏保持可见；面板使用独立的 18dp 顶圆角浅中性背景，不再复用白色的“更多”菜单背景。顶部 10dp 留白和分组 Header 均使用 `bottom_chrome`，分组卡片主体继续使用 12dp 圆角白色容器且不叠加外描边与 Header 横线。Header 以“分组名称、数量、重命名、新建标签”形成完整操作作用域；两个图标按钮保留 48dp 触控区。标签行继续以紧凑的 48dp 高度显示“标题 + 站点”两行信息；当前标签浅色容器是唯一主要行级强调。底部只保留带 1dp 分隔线的全宽“新建分组”。面板支持拖动排序/移组，打开期间始终隐藏悬浮球，避免遮挡分组操作。
- “收藏”弹出带搜索框的收藏列表，点击条目会关闭弹框并在当前 Tab 打开；“添加收藏/编辑收藏”是独立操作。内置首页禁用添加当前页，普通网页根据 URL 是否已收藏动态显示“添加收藏”或“编辑收藏”。
- 弹框预填当前网页的标题和 HTTP(S) URL，两个字段均可编辑。未收藏时“保存”创建收藏；已收藏时加载已保存值，可更新或“取消收藏当前页”。
- 编辑后的 URL 未写 scheme 时补全 `https://`，并拒绝非 HTTP(S) 地址和与其他收藏重复的 URL。
- WebView 通过 `onReceivedIcon` 捕获网站实际 Favicon，压缩为最大 64px 的 PNG 后写入应用私有目录 `files/bookmark_icons/`。收藏表只保存相对 `icon_path`，不保存图片 BLOB。
- 内置首页只读取本地图标，不会为展示收藏而访问各个网站；图标不存在、损坏、超限或收藏被编辑到其他域名时，继续显示原有的标题首字母兜底。
- 收藏数据保存在 SQLite `bookmarks` 表。保存、更新或取消收藏后，所有正打开的内置首页会重新渲染。

### 5.2 搜索引擎管理

- 入口位于“设置 -> 管理搜索引擎”和内置首页收藏标题右侧。
- 管理页采用紧凑列表展示名称、模板和默认状态；长按专用手柄可拖拽排序，读屏用户可使用上移/下移动作。排序只改变列表位置，不改变默认搜索引擎。
- 默认预置 Baidu、Bing、Google、DuckDuckGo、Brave、GitHub 和 Yandex；用户可以新增、编辑或删除任意条目，也可以显式选择默认搜索引擎。首次没有选择时使用稳定的内置 Baidu ID；失效的非空默认 ID 不回退到第一项，首页和地址栏搜索会禁用，直到用户重新选择有效默认项。删除默认项时优先选择后继、否则前驱；删除最后一项后清空默认选择。Yandex 使用官方 HTTPS 搜索模板 `https://yandex.com/search/?text={query}`。
- 名称长度限制为 1–40 字符；URL 模板必须是不含用户凭据的 HTTP(S) 地址并包含 `{query}`。
- 配置保存在 SQLite `search_engines` 表，返回浏览器时已打开的内置首页会刷新。

### 5.3 搜索结果页快速切换

- `SearchPageResolver` 使用搜索模板中 `{query}` 之前的完整字符串作为搜索 URL 前缀；多个模板同时命中时选择最长前缀。
- 命中后，地址栏显示解码后的 query，但 Tab 持久化、冷启动恢复和 WebView history 仍只保存真实 URL。query 未修改时右侧为刷新；编辑后为搜索；绝对 HTTP(S) 输入优先按网址前往；空输入禁用。
- 底部工具栏上方显示全部已配置引擎的横向候选条。点击其他引擎使用当前地址栏中的已编辑 query；若地址栏是绝对 HTTP(S) 草稿则不劫持为搜索。候选切换只作用于当前搜索页，不会改写应用级默认；默认值需在搜索引擎管理页显式选择。
- 候选条高 44dp、外侧留白 8dp；候选按实际 14sp 文本测量并限制在 76–132dp。未选项上方显示 2dp 横线和有界按压反馈，当前项使用 Bold、底部 3dp 品牌色横线和独立读屏描述，Tab 之间使用 16dp 高竖向分隔。
- 切换区与工具栏使用同一背景且中间无分割线。普通页隐藏切换区，并在工具栏顶部显示 1dp 分割线。
- 搜索引擎被删除、模板变化、重定向或解析失败时，会清除临时搜索上下文、恢复显示真实 URL，并原子刷新地址文字、图标、读屏文案和点击动作，避免旧 query 泄漏到后续页面。

### 5.4 首页设置

设置页提供两种互斥模式：

1. **内置首页（默认）**：没有已保存 Tab 时的冷启动和新建 Tab 加载居中搜索 + 轻量快捷收藏的 HTML 首页。
2. **自定义网址**：只接受 HTTP(S) URL；未写 scheme 时自动补全 `https://`。

修改后用于新建 Tab；没有已保存 Tab 时也作为启动页。已有 Tab 冷启动按各自最后目标 URL 恢复，不强制重载或覆盖当前正在浏览、自动托管或此前加载失败的外部网页。

### 5.5 设置分类与应用语言

- 设置页按“显示与语言、浏览体验、兼容性与网络、自动化与规则、标签与会话、隐私与数据、诊断与支持”分组；重排只改变信息架构和视觉层级，不改变各设置的保存时机、仓储或清理语义。
- “语言”入口支持跟随系统、简体中文和 English。选择后立即持久化并重建设置页；切换不会清除或改写主题、User-Agent、首页、规则、搜索引擎、收藏、Cookie 或站点数据。
- 为避免打断浏览和丢失网页表单，语言切换不强制重建仍承载 WebView 的 `BrowserActivity`。应用级资源会同步更新；新打开的界面、新建或重载的内置首页、通知及下次启动使用新语言。
- `AppLanguage` 使用稳定 key，`AppLanguageSettingsRepository` 隔离持久化，`AndroidAppLanguageController` 负责把领域选项映射到 Android `Configuration`；未知或缺失值安全回退为跟随系统。
- 当前仅内置中文和英文资源；“跟随系统”按 Android 语言优先列表选择其中最先出现的中文或英文，没有匹配时回退默认中文。

### 5.6 主题调色板与加载进度

- 设置页的“主色”调色板提供六个稳定预设：靛蓝、橙色、翡翠、紫罗兰、玫红和青色；默认为靛蓝。
- `ThemePalette` 只定义稳定配置 ID，`ThemeSettingsRepository` 隔离持久化，`AndroidThemePaletteCatalog` 是唯一颜色资源映射，`ThemedActivity` 在布局创建前应用主题。
- 主色同时作用于系统控件、悬浮球空闲态、Tab/搜索引擎选中态、内置首页按钮与收藏兜底图标。“正在托管”仍使用语义化绿色，不与主色混淆。
- 内置首页不保存第二份颜色配置；`HomePageDocument` 每次渲染时将当前 `ThemeColorScheme` 注入 CSS token。
- 网页加载进度是地址栏固定 52dp 容器内、叠加在底边的 2dp 无背景细线，颜色取当前主色；仅在 `1..99` 显示，完成后立即隐藏。进度条是容器内 overlay，`VISIBLE/GONE` 不参与页面区域的纵向测量，因此不会让网页内容产生 2dp 上下抖动；非当前 Tab 的 `onProgressChanged` 不更新全局指示器，切换 Tab 时使用目标 WebView 自身进度重绘。
- 主题使用独立 SharedPreferences，不改 SQLite schema、数据库版本或应用版本号。所有 UI Activity 与浏览服务统一运行在 `:web` 进程，避免跨进程 SharedPreferences 缓存导致颜色不同步。

### 5.7 User-Agent 与 PC 模式

- 未配置覆盖时，浏览器使用 `WebSettings.getDefaultUserAgent()` 返回的系统 WebView 默认移动 UA；项目之前也没有给 `userAgentString` 赋值。
- 设置页展示当前系统 UA，并提供“移动端 UA”和“PC UA”两个独立覆盖入口。移动端留空回退系统值；PC 端留空时从有效移动 UA 转换。
- 自动 PC 转换用 `X11; Linux x86_64` 替换移动平台段，移除 `Android`、`wv`、`Version/4.0` 和 `Mobile` 标记，但保留系统 WebView 当前的 Chrome/WebKit 版本，不在 APK 中冻结容易过时的浏览器版本。
- 自定义 UA 最长 512 个字符，只允许可见 ASCII，拒绝换行和其他控制字符，防止 HTTP 头拼接注入。
- “更多 -> 桌面版网站”只修改当前 Tab，同时切换 UA、`useWideViewPort` 和 `loadWithOverviewMode`，然后重载当前页。新 Tab 默认仍为移动模式。
- `browser_tabs.desktop_mode` 持久化每个 Tab 的选择，进程重启后会在首次导航前恢复对应 UA。该列已直接合并到完整 v1 基线，运行时不使用 `onOpen` 或 `ALTER TABLE` 修补开发旧库。

## 6. 密码与登录态方向

### 6.1 当前状态

- 项目没有实现自有密码数据库。
- 没有通过 JavaScript 读取账号或密码。
- 当前分组内 WebView 不主动清除 Cookie 和 DOM Storage，网站可依靠自身 Cookie 维持登录状态；仅在支持 `MULTI_PROFILE` 时不同分组使用不同 WebView Profile，否则所有分组共享系统 WebView 数据。

### 6.2 推荐方向

参考轻量 WebView 浏览器的做法，首版采用：

- Cookie/LocalStorage 负责保持网站登录状态；支持 `MULTI_PROFILE` 时共享边界是标签分组，不支持时共享边界是系统 WebView boundary。
- Android Autofill 与 Bitwarden、KeePass、1Password 等外部密码管理器负责保存和填充密码。
- 设置页可分项清除 Cookie、缓存、WebStorage 和历史。清历史会停止相关自动化并将所有 Tab 重置到当前首页；收藏、规则、搜索引擎、主题和 User-Agent 设置保留。
- 后续实现无痕 Tab，使其不读取或持久化普通浏览数据；当前版本尚未提供无痕模式。

暂不自建 `CredentialVault`。如果未来产品要求内置密码查看、编辑、导入、导出或同步，必须独立设计 Android Keystore 加密、用户认证、来源隔离和反钓鱼策略。

自动化安全边界：

- 订阅规则不得读取 `input[type=password]`。
- `extractText` 不得提取密码字段。
- `input` 规则不得携带明文账号密码。
- AI 模型、日志和执行检查点不得接收密码值。

## 7. 当前架构

项目采用单 Gradle 模块、包级 Clean Architecture。首版规模不足以支撑多模块带来的构建与边界成本，后续再按编译和团队协作需求拆分。

```text
app/src/main/
├── AndroidManifest.xml
├── assets/
│   ├── models/intent_classifier_v1.json
│   ├── automation/nodeloc_auto_browse_v1.json
│   └── home/index.html             # 受控内置首页模板
├── java/com/panda/aibrowser/
│   ├── AIBrowserApplication.kt
│   ├── AppGraph.kt                  # 进程级依赖组合根
│   ├── core/                        # 错误与日志
│   ├── domain/
│   │   ├── automation/              # 规则、会话、仓储端口
│   │   ├── autobrowse/              # 站点配置、帖子候选、排序端口与状态
│   │   ├── bookmarks/               # 收藏实体、仓储与首页策略端口
│   │   ├── home/                    # HTML 首页渲染端口
│   │   ├── search/                  # 搜索引擎实体、校验与仓储端口
│   │   ├── tabs/                    # Tab 实体与仓储端口
│   │   ├── taskstatus/              # 脱敏任务快照、展示投影与读取端口
│   │   ├── theme/                   # 调色板、颜色方案与配置端口
│   │   ├── useragent/               # UA 校验、PC 转换与设置端口
│   │   └── model/                   # ModelRuntime 端口
│   ├── data/
│   │   ├── automation/              # SQLite 仓储、JSON 编解码
│   │   ├── autobrowse/              # assets 配置与端侧帖子排序器
│   │   ├── bookmarks/               # SQLite 收藏与 SharedPreferences 首页设置
│   │   ├── home/                    # assets HTML 读取与安全 JSON 注入
│   │   ├── search/                  # SQLite 搜索引擎仓储
│   │   ├── tabs/                    # SQLite Tab 仓储
│   │   ├── taskstatus/              # 进程内存中的有界快照与 InMemory/AtomicReference adapter
│   │   ├── model/                   # assets 模型实现
│   │   ├── theme/                   # SharedPreferences 与 Android 调色板资源映射
│   │   ├── useragent/               # User-Agent 本地覆盖配置
│   │   └── subscription/            # HTTPS 下载与签名验证
│   ├── automation/                  # 规则执行器、站点自动浏览引擎、协调器与状态发布器
│   ├── service/                     # 前台托管服务
│   └── ui/                          # Browser、Settings、Rule/Search Management、悬浮球
│       ├── miniwindow/              # 独立状态型 PiP；不持有 WebView
│       ├── tabs/                    # TabSessionManager、焦点策略
│       └── theme/                   # Activity 主题应用与变更检测
└── res/
    ├── layout/
    ├── drawable/
    ├── values/
    └── xml/
```

依赖方向：

```text
UI / Service / Data
        ↓
      Domain
```

核心执行链：

```text
BrowserActivity
  -> TabSessionManager
  -> WebAutomationEngine(tabId) × N
  -> AutomationSessionCoordinator
  -> AutomationRepository
  -> SQLiteAutomationRepository
```

订阅导入链：

```text
SettingsActivity
  -> RuleSubscriptionClient
  -> SignatureVerifier
  -> RuleJsonCodec
  -> AutomationRepository
```

规则启停链：

```text
SettingsActivity
  -> RuleManagementActivity
  -> RuleSiteGrouping
  -> AutomationRepository.setRuleEnabled
  -> SQLiteAutomationRepository
  -> findMatchingRule 只选择 enabled 规则
```

内置首页链：

```text
BrowserActivity
  -> HomePageRenderer
  -> SearchEngineRepository + BookmarkRepository
  -> AssetHomePageRenderer
  -> HomePageDocument 安全序列化
  -> WebView 内部 HTTPS 来源

SearchEngineManagementActivity / SettingsActivity
  -> SearchEngineRepository + HomePageSettingsRepository
  -> SQLiteSearchEngineRepository + SharedPreferencesHomePageSettingsRepository
```

详细设计见 [docs/architecture.md](docs/architecture.md)。

## 8. 技术栈

| 类型 | 选择 | 原因 |
|---|---|---|
| 语言 | Kotlin | Android 主流语言、空安全和密封类型适合规则建模 |
| 构建 | AGP 9.3.0 + Gradle 9.7.0 | 使用 AGP 内建 Kotlin，减少插件兼容问题 |
| Android | compile/target SDK 36，min SDK 26 | 覆盖 Android 8.0 及以上，使用现代后台和 Autofill 基线 |
| UI | XML Views | 控制依赖和安装体积 |
| 浏览器 | System WebView | 复用系统 Chromium/WebView 实现 |
| 存储 | SQLiteOpenHelper + WAL | 轻量并支持主进程与 `:web` 进程并发访问 |
| 网络 | HttpURLConnection | 当前订阅场景简单，避免增加网络库体积 |
| 签名 | SHA256withRSA | 使用 Android/JCA 内建实现 |
| 本地 AI | `ModelRuntime` 意图分类器 + `TopicExtractionModel` 帖子排序器 | 先稳定接口和硬约束，再替换 LiteRT/ONNX 推理后端 |

### 8.1 当前本地 AI 的实现边界

当前版本**没有集成 llama 或其他通用大语言模型**。APK 中不包含 GGUF 模型、llama.cpp/JNI、Tokenizer、KV Cache，也未引入 LiteRT 或 ONNX Runtime。当前“本地 AI”由两个纯 Kotlin、可审计的轻量推理实现组成；另有尚未接入 UI/组合根的安全模型目录和下载数据层：

1. **页面意图分类**：`AssetLinearModelRuntime` 从 `assets/models/intent_classifier_v1.json` 加载标签偏置和关键词权重。浏览器将“标题 + URL”分词计数，计算 `bias + Σ(词权重 × 词频)`，再通过 Softmax 输出 `general/search/shopping/article` 及其分数。结果只在内部用于结构化规则匹配，不再显示为地址栏下方的状态文案；它也不是 LLM 语义理解的置信度。
2. **NodeLoc 帖子选择**：WebView 内的受控 JavaScript 先按 CSS selector 把列表转为有上限的 `TopicCandidate`；`LinearTopicExtractionModel` 再硬性排除受限、已访问、非 HTTPS、非允许 host、URL/标题/分类不合法的候选，最后使用“未读、摘要、分类、回复数、标题长度、列表位置”等结构化特征做线性排序。

NodeLoc JSON 中的 `selectionPrompt` 和 `postPrompt` 目前只是可读、可审计的策略描述，也是未来模型输入的预留字段。当前线性排序器不解析提示词，访问权限和导航安全性依靠代码硬约束，不依赖模型“听话”。

`assets/models/model_catalog_v1.json` 固定 Qwen GGUF 的不可变版本、文件大小、SHA-256、许可、默认源和中国备选源。`VerifiedModelDownloader` 已实现应用私有目录临时文件、空间检查、受控重定向、取消/重试、长度与摘要校验、`fsync` 和原子安装；它当前故意没有接入启动流程或设置页，因此不会自动查询国家、下载约 469 MiB 模型或启用 llama 推理。

当前数据流：

```text
页面分类：标题 + URL -> 分词/词频 -> 线性打分 -> Softmax -> 意图标签

帖子选择：WebView DOM -> TopicCandidate -> 安全硬过滤 -> 结构化特征打分 -> 候选 ID -> 自动浏览
```

这种实现体积小、启动快、结果确定且容易审计，适合结构稳定的已知站点；它不具备通用语义理解、内容生成或从任意未知页面自动推断帖子结构的能力。因此对外应准确表述为“**本地轻量分类器 + 站点规则引擎 + 结构化线性排序器**”，而不是“已集成本地 LLM”。

#### llama/本地 LLM 演进方向

未来若引入 llama.cpp，不应直接用生成式模型替换只有 `classify()` 的 `ModelRuntime`。应新增结构化页面决策端口，让模型只能返回输入候选集中的 ID：

```kotlin
interface StructuredPageModel {
    suspend fun selectTopics(request: TopicSelectionRequest): TopicSelectionResult
}

data class TopicSelectionResult(
    val selectedCandidateIds: List<String>,
    val excludedCandidateIds: List<String>,
    val reasonCodes: Map<String, String>,
)
```

推荐链路为“DOM 受限抽取 -> 代码硬过滤 -> 本地 LLM 语义选择 -> JSON schema 校验 -> 候选 ID 白名单复核 -> 确定性排序兜底”。即使引入 LLM，host、URL、权限、登录、回复、点赞、投票、购买等安全边界仍由代码强制执行。

完整集成还需要 GGUF 模型管理与校验、llama.cpp JNI/CMake 封装、Prompt/JSON 协议、推理取消与超时、单实例任务队列、内存降级和线性模型兜底。已知站点保留当前确定性引擎；本地 LLM 优先用于未知站点的候选链接语义分类，避免为简单规则引入过大的 APK、内存和耗电成本。

## 9. 自动化规则

### 9.1 支持的动作

| 动作 | 说明 |
|---|---|
| `wait` | 等待指定毫秒数，最大 60 秒 |
| `click` | 点击 CSS selector 对应元素 |
| `input` | 向表单元素输入普通文本 |
| `navigate` | 导航到 HTTP(S) URL |
| `extractText` | 读取元素文本并确认步骤完成；当前只记录字段名，不持久化页面正文值 |

执行器只把结构化 `RuleStep` 映射为固定脚本模板，不执行订阅方提供的任意 JavaScript。

### 9.2 订阅信封

订阅地址必须使用 HTTPS。响应格式：

```json
{
  "algorithm": "SHA256withRSA",
  "payload": "BASE64_ENCODED_UTF8_JSON",
  "signature": "BASE64_SIGNATURE"
}
```

`payload` 解码后：

```json
{
  "schemaVersion": 1,
  "rules": [
    {
      "id": "example-headline",
      "name": "读取标题",
      "version": 1,
      "enabled": true,
      "hostPattern": "example.com",
      "intent": "general",
      "steps": [
        { "type": "wait", "millis": 1000 },
        { "type": "extractText", "selector": "h1", "key": "headline" }
      ]
    }
  ]
}
```

防御性限制：

- 单个响应信封最大 1.5 MiB。
- 解码后的 payload 最大 1 MiB。
- 单订阅最多 1,000 条规则。
- 单规则最多 100 个步骤。
- 拒绝非 HTTPS 订阅和跨域重定向。
- 导入前必须使用订阅方固定 RSA 公钥验签。
- 低版本规则不会覆盖已保存的高版本规则。

### 9.3 网站规则管理

入口位于“设置与规则订阅 -> 管理网站规则”。页面按规则的 `hostPattern` 分组，用户可以逐条开启或关闭；摘要同时展示当前启用数量、版本、意图和来源类型。

开关直接写入 SQLite `rules.enabled`，`findMatchingRule` 只会选择已开启规则。关闭只影响后续匹配，不中断已经运行的托管任务。同一订阅再次同步时，新版规则内容会更新，但本地开关选择保留；新增规则则采用订阅中的默认 `enabled` 值。

### 9.4 NodeLoc 自动浏览

内置配置位于：

```text
app/src/main/assets/automation/nodeloc_auto_browse_v1.json
```

执行链路：

```text
用户点击悬浮球
  -> 开启 NodeLoc 自动浏览
  -> 打开 /latest
  -> 固定 DOM selector 抽取候选主题
  -> 标记并预过滤列表中的 read-permission-blocked / no-permission 主题
  -> LinearTopicExtractionModel 执行其余硬约束和本地排序
  -> 进入主题并检查明确的访问拒绝文案
  -> 可读：按配置停留和滚动
  -> 受限：快速跳过，不计入已读
  -> 停留完成：抽取页尾 New & Unread Topics，交给 TopicExtractionModel 硬过滤和排序
  -> 排除已访问、受限、当前、已排队和同批重复项，将结果追加到有界队列尾部
  -> 停留完成：若 Red Envelope 存在、未耗尽、剩余数大于 0 且领取提示匹配，从中性短评白名单回复一次
  -> 回复前同步预留主题；刷新、重启或同一会话再次遇到该主题均不重复尝试
  -> 下一主题，或到期重新加载列表
```

当前本地模型是可审计的小型线性排序器，先强制排除列表 DOM 已标记无阅读权限的候选，再校验 HTTPS、站点 host、主题 URL、标题/分类黑名单和已访问集合，最后对“未读、摘要、分类、回复数、标题长度、列表新鲜度”特征打分。`selectionPrompt` 和 `postPrompt` 在 JSON 中保留为可审计策略和未来模型输入；当前安全性依靠代码中的硬约束，不依赖模型“听话”。

| JSON 分组 | 当前值/用途 |
|---|---|
| `selectors` | NodeLoc 列表行、链接、标题、摘要、分类、回复数、topic id，以及 `.read-permission-blocked` / `.topic-status.read-permission.no-permission` 受限标记 |
| `constraints` | host/URL 白名单、标题/分类排除、等级限制页文案正则 |
| `totalDwellTimeMs` | 270,000 ms，每个可读主题阅读窗口的中心值 |
| `dwellTimeJitterMs` | 60,000 ms，实际阅读窗口为 3.5–5.5 分钟，覆盖多轮约 60 秒上报并为末次失败留出容错，但不把 6 分钟上限当作固定公式 |
| `scrollIntervalMs` | 13,750 ms，低频滚动间隔的中心值 |
| `scrollIntervalJitterMs` | 4,250 ms，实际间隔为 9.5–18 秒，运行时显式避开整秒节点 |
| `scrollViewportRatio` | 0.58，每次滚动的视口比例 |
| `listReloadIntervalMs` | 300,000 ms，最新列表刷新周期 |
| `listReadyDelayMs` / `topicReadyDelayMs` | 列表 DOM 和主题正文的稳定等待 |
| `restrictedExitDelayMs` | 800 ms，确认受限后的跳出延迟 |
| `redEnvelopeReply.enabled` | 是否启用 Red Envelope 条件回复；只随用户主动开启的 NodeLoc 自动浏览会话运行 |
| `redEnvelopeReply.envelopeSelector` / `exhaustedClass` | `.red-envelope-display` / `exhausted`，定位组件并拒绝已耗尽状态 |
| `redEnvelopeReply.remainingValueSelector` / `statusSelector` / `claimableTextRegexes` | 同时校验剩余数大于 0 和“回复可领取”提示，不能只凭标题文本触发 |
| `redEnvelopeReply.topicReplyButtonSelector` / `composerSelector` / `submitButtonSelector` | 只操作主题底部回复、空白 Discourse 编辑器和其提交按钮；已有草稿时安全放弃 |
| `redEnvelopeReply.neutralComments` | `支持`、`好厉害`、`感谢分享`；按 topic id 稳定选择，配置限制 1–12 条、每条最多 24 字且不得换行 |
| `redEnvelopeReply.composerReadyDelayMs` / `submitReadyDelayMs` / `submitSettleDelayMs` | 900 / 350 / 3,000 ms；分别等待编辑器、输入状态和提交后的页面稳定 |
| `relatedTopics.containerSelector` / `listSelector` / `rowSelector` | 只在 `.more-topics__container` 内定位 `.more-topics__list` 和其中的主题行，不扫描正文链接 |
| `relatedTopics.headingSelector` / `headingTextRegexes` | 列表标题必须匹配 “New & Unread Topics” 或其中文等价文案，避免混入 Suggested Topics |
| `relatedTopics.maxCandidates` / `maxAppendsPerTopic` | 每页最多向模型提供 20 个结构化候选，每个已读主题最多追加 6 项 |
| `relatedTopics.maxQueueSize` | 总队列最多 64 项；达到容量后保留已有顺序并忽略新候选 |
| `relatedTopics.selectionPrompt` | 页尾候选的可审计模型策略；模型只选择输入候选 ID，不得生成 URL 或执行网页动作 |
| `model.weights` | 线性排序特征权重 |

受限主题采用双层判定：列表阶段读取 NodeLoc 明确的权限 class 并在本地模型硬约束中预过滤；进入页面后再匹配“本主题需要…信任等级才能阅读”、“This topic requires … trust level to read the content”、“Please increase your trust level…”等明确拒绝文案作为兜底。可正常阅读的帖子即使正文提到“等级 ≥ 白银会员”，也不会被误判。规则不硬编码 topic id，而是依据站点提供的结构化权限标记和实际拒绝文案。

Red Envelope 回复也是当前主题任务的一部分：先完成 75 秒停留，再检查结构化组件状态，最后进入下一主题。`SharedPreferencesTopicReplyAttemptRepository` 在点击回复按钮前同步记录 `siteId + topicId`，采用 at-most-once 语义；极端存储/进程故障宁可漏掉一次，也不重复公开发帖。账本最多保留 4,096 个不同主题且不淘汰旧记录，达到上限后拒绝新的自动回复。该动作不调用站点私有 API、不覆盖已有编辑器草稿、不接受远程评论文本，也不会在普通帖子或只有“Red Envelope”字样的正文中触发。卸载或清除应用数据会移除本地防重复记录；服务端仍负责最终的红包领取资格校验。

页尾主题不会直接驱动导航。`RelatedTopicQueuePlanner` 把有上限的 DOM 候选交给当前 `TopicExtractionModel`；现阶段实际实现仍是 `LinearTopicExtractionModel`，使用与 `/latest` 相同的 HTTPS、host、URL、权限、标题和分类硬约束及结构化特征评分，不是 llama。`TopicQueueMergePolicy` 再按 topic id 与忽略 query/fragment 的规范 URL 双重去重，保持模型顺序追加到队尾。5 分钟列表刷新仍会执行，但刷新得到的新候选也采用队尾合并，不再清空尚未消费的页尾任务。

自动浏览运行时，悬浮球面板在开关下方显示“后续队列 · N”。弹层按实际出队顺序显示帖子标题，第一项标记为“下一篇”；入队、出队和停止会实时刷新。`AutoBrowseQueueItem` 只保留 topic id 和标题，只存在于 `:web` 进程内，不携带 URL、Cookie 或正文，也不写入 PiP/App Widget 共用的持久化状态。进程被终止或冷启动后队列直接为空，不自动恢复。当前界面为只读，不支持手动删除、重排或跳转。

未来迁移云端时，应增加“签名云端配置提供器”，验签、schema 校验和站点白名单通过后才生效；网络、验签或解析失败时必须回退到这份 assets 配置。

### 9.4.1 NodeLoc 每日签到（独立一次性任务）

签到不再是自动浏览流程的隐式定时步骤。用户从“设置 -> 自动化与规则 -> NodeLoc 每日签到”进入独立页面，选择目标标签分组后打开一次性开关。目标分组决定执行时使用的实际 WebView 数据边界：支持 `MULTI_PROFILE` 时为该分组 Profile，否则为共享系统 WebView boundary；不会导出、复制或迁移当前分组的 Cookie、历史、缓存或页面状态。

独立配置位于：

```text
app/src/main/assets/automation/nodeloc_check_in_v1.json
```

执行链路：

```text
用户选择分组并打开开关
  -> Android 13+ 先确认通知权限
  -> 创建一次性签到请求并绑定目标分组 Profile
  -> 根据实际 Profile 占用情况进入 pending，等待当前主题或共享 Profile 的安全边界
  -> 打开 /latest，检查已签到状态
  -> 未签到时最多执行一次签到按钮 click
  -> 读取受控结果文案/状态并保留最近终态
  -> 无论成功、已签到、按钮缺失、登录失效、网络失败或脚本异常，开关自动关闭
```

状态机为 `OFF -> PENDING_BOUNDARY -> PREPARING -> EXECUTING -> VERIFYING -> OFF`。支持 `MULTI_PROFILE` 时，同组自动浏览与签到互相串行，不同分组可以并行且数据隔离；不支持时所有分组归一到同一共享 Profile，UI 必须提示数据共享，所有分组自动化按共享 Profile 串行。断网、点击通知“暂停全部”、目标分组被删除或进程结束都会结束当前请求，网络恢复或下次启动不会自动重放。单次请求使用 `requestId` 隔离异步回调，动作门禁采用 at-most-once 语义；这表示一次用户开启最多一次 click，不承诺进程故障下的 exactly-once。

签到资产只允许以下字段：`schemaVersion`、`siteId`、`entryUrl`、`allowedHosts`、`buttonSelector`、`checkedInClass`、`successTextRegexes`、`pageReadyDelayMs`、`resultSettleDelayMs`、`executionTimeoutMs`。旧的 `nodeloc_auto_browse_v1.json` 不再包含 `dailyCheckIn`；不存在 `enabled`、`initialDelayMs`、`fallbackIntervalMs` 或 retry 字段，也没有 10/15 分钟兜底行为。

### 9.4.2 签到配置与数据边界

选中的分组和最近一次终态可写入本地设置，活动 `requestId`、pending 状态和执行中的 WebView 不持久化。分组删除前先取消签到，再按分组生命周期清理 Profile 数据；支持 `MULTI_PROFILE` 时多个分组登录同一网站，各自 Cookie 保持隔离；不支持时所有分组共享系统 WebView 数据，不能提供 Cookie 隔离。签到执行器只绑定实际目标 Profile，不将源 Tab 的 Cookie 复制到临时 WebView。

### 9.5 通用网页链接选择演进

已预留 `PageLinkSelectionStrategy` 领域端口，后续可接入本地 AI 模型、正则匹配器或确定性打分器。为避免模型生成任意导航地址，推荐的数据流是：

```text
当前 WebView
  -> 固定 DOM 脚本抽取受限数量的 href / 链接文本 / 附近文本
  -> 代码校验 HTTPS、host、URL 格式并为候选分配 ID
  -> PageLinkSelectionStrategy 选择候选 ID
     -> 本地 AI：根据标题、上下文和提示词排序
     -> 正则/算法：依 URL 模式、DOM 特征或分数排序
  -> 自动浏览引擎只访问被选中且通过硬约束的原始候选链接
```

“将网页输入模型”不应包含 Cookie、表单值或无上限的原始 HTML；首版应使用本地推理，并且只向策略层传递结构化候选。这样本地模型、正则和其他算法可共用同一执行引擎与安全校验。

## 10. 权限

当前 APK 只声明：

```text
android.permission.INTERNET
android.permission.ACCESS_NETWORK_STATE
android.permission.POST_NOTIFICATIONS
android.permission.FOREGROUND_SERVICE
android.permission.FOREGROUND_SERVICE_SPECIAL_USE
```

明确不申请：

```text
android.permission.SYSTEM_ALERT_WINDOW
```

Android 14 及以上使用 `specialUse` 前台服务类型。发布 Google Play 前需要准备用途说明、任务被中断的用户影响和功能演示视频，最终是否允许由商店审核决定。
`ACCESS_NETWORK_STATE` 是无运行时弹窗的普通权限，只用于判断默认网络是否经系统验证可访问互联网；不请求位置信息，不读取 SSID 或网络内容。

## 11. 构建与验证

### 11.1 环境

- Android SDK Platform 36
- Android Build Tools 36.0.0
- JDK 17 或更高版本
- Gradle Wrapper 9.7.0

首次本地构建前，确保 `local.properties` 指向 Android SDK：

```properties
sdk.dir=/path/to/Android/sdk
```

### 11.2 常用命令

```bash
./gradlew :app:assembleDebug
./gradlew :app:lintDebug
./gradlew :app:assembleRelease
```

日常修改默认执行受影响的测试分组，不再默认重跑全量 JVM 测试：

```bash
./scripts/run-tests.py list
./scripts/run-tests.py run widget
./scripts/run-tests.py run automation widget
./scripts/run-tests.py changed --dry-run
./scripts/run-tests.py changed
```

`scripts/test-groups.json` 是分组、源码路径和测试类的唯一映射数据源。`changed` 会合并相对 `HEAD`
的已跟踪改动和未跟踪文件；只修改功能模块时执行该模块分组，资源改动追加 `resources`
契约组。无法识别的 `app/src` 文件会直接失败并要求补充映射，不会静默漏测。

设备测试必须显式追加 `--device`，避免常规 JVM 修改意外启动模拟器或真机流程：

```bash
./scripts/run-tests.py run downloads --device
./scripts/run-tests.py changed --device
```

仅在构建脚本、Manifest、Gradle/依赖、混淆规则、发布候选版或明确的跨模块回归中执行全量：

```bash
./scripts/run-tests.py full
./scripts/run-tests.py full --device
```

新增或移动测试类后先校验分组覆盖：

```bash
./scripts/run-tests.py validate
```

发布脚本和 GitHub Release pipeline 仍保留全量 JVM 测试、Lint 与 Release 构建，不受开发期分组策略影响。

### 11.3 开发期数据策略

首个对外 Release 前，主数据库与下载数据库都只维护一份完整 v1 schema：当前全部表、列、索引和种子数据由 `onCreate` 一次建立，不保留 `onOpen` 自愈、`ALTER TABLE` 迁移、旧密文列或旧载荷解码。开发数据可重置，数据库版本与应用 `versionCode` 不因开发期结构调整而提升；安装过早期开发包时，应先清除应用数据或卸载重装。`v0.1.0` 对外发布后即锁定该基线，任何不兼容 schema 变更必须恢复正常的版本升级与迁移测试。

### 11.4 最近验证记录

验证日期：2026-08-21。

- Debug APK 构建成功，2,579,835 bytes（约 2.46 MiB）。
- 本地签名 R8 Release APK 构建成功，328,556 bytes，SHA-256 为 `7a7c3ad6b6605d0c71d954ef885af6849a690fb0e51d3b81346ae41fc238687c`；签名证书 DN 为 `O=sofa-tv`，证书 SHA-256 为 `37f16bb9529a3f78e237b11ffba3d0190132f2ec4ef925a97ddd2fea826d2a5f`。
- JVM 全量基线为 198/198 通过，覆盖通知权限、诊断日志、模型目录/来源路由、安全模型下载、HTTPS 分片下载、浏览数据协调、历史二次清理、外跳 latest-wins、标签跨组策略、插件目录/资源完整性、网络过滤决策、任务快照、PiP 常亮三条件策略与设置监听契约、导航开始时只更新 Tab URL 的持久化不变量，以及底栏 Tab 数量描边资源的固定尺寸和状态；全部结果为 0 failures、0 errors、0 skipped。随后将 Tab 数字/描边改为中性前景色时，仅按低负载策略重跑对应 3 项资源测试，3/3 通过，未重复执行全量测试。
- Android Lint：0 errors。
- Android 16/API 36 Pixel 10 Pro AVD 的 instrumentation 历史基线为 4/4 通过；本次更新后 `compileDebugAndroidTestKotlin` 通过，但因设备已安装正式签名 Release，没有卸载数据来强行安装 Debug 测试包，因此不把本次编译计为新的 instrumentation 设备通过。
- Android 16/API 36 正式签名 Release 状态型 PiP 验收：`AutomationMiniWindowActivity` 进入独立 `mode=pinned` 任务，边界为 `522,2337–1232,2736`；同时 `BrowserActivity` 与 WebView 仍为 `1280×2856` 全屏任务。NodeLoc 自动浏览在小窗可见时继续从列表进入主题；点击系统关闭按钮后 pinned 任务消失，而悬浮球仍显示 `Running`。验收后已停止自动浏览。PiP 参数中的两个 `RemoteAction` 已由源码和 instrumentation 断言约束，但 API 36 AVD 的系统菜单只绘制系统关闭/展开/设置按钮，因此其可见呈现仍需真机/OEM 矩阵。
- Android 16/API 36 正式签名 Release PiP 常亮验收：自动化控制中开关开启时，`dumpsys window` 将 pinned 的 `AutomationMiniWindowActivity` 识别为 `mHoldScreenWindow`；停止自动浏览后 pinned Activity 与 hold-screen 持有者同时消失。开关关闭后再次进入 PiP，pinned Activity 正常存在，但系统没有 `mHoldScreenWindow`。验收结束后已停止任务并把开关恢复为默认关闭。该证据证明 Window flag 的开关与释放，不等同于已完成真机长时间屏幕超时/耗电验收。
- Android 16/API 36 正式签名 Release 多 Tab 冷启动恢复验收：保留原 NodeLoc Tab，新建 `https://restore-a.invalid/alpha` 和 `https://restore-b.invalid/beta` 两个不可达 Tab，并保持后者为当前 Tab；强制停止再启动后，Tab 数仍为 3，两个不可达目标 URL 均保留，地址栏和 active 记录均恢复为 `restore-b`。验收产生的两个临时 Tab 已删除，原 NodeLoc Tab 保留。
- Android 16/API 36 正式签名 Release 底栏 Tab 数量按钮验收：初版 28×26dp 轮廓经截图复核判定偏重后，收紧为 24×24dp、6dp 圆角和 1.5dp 描边；最终与后退、前进、首页、更多图标的视觉尺寸和中心线一致。五个约 84×52dp 触控槽位保持等宽，数字 `1` 无裁切，点击仍打开 `tab_list_panel`；验收后已停止应用并关闭临时 AVD。此设备证据完成于描边仍使用主题色时，后续中性前景色调整仅完成资源定向测试和 Debug 资源编译，未重复启动 AVD。
- ADBLOCK-01 增加的设置开关断言已编译，但本次设备重跑在安装阶段因“模拟器已安装正式签名 Release，Debug 签名不匹配”而执行 0 项；为保留 NodeLoc 登录态未卸载现有 Release。因此新开关只有构建/JVM 证据，暂无新的设备通过结论。
- APK 权限检查确认不存在系统悬浮窗权限。
- Android 16 模拟器内置首页验收：冷启动正确加载 assets HTML，搜索框水平居中，保留的 `Latest topics - NodeLoc` 收藏以小屏 3 列快捷入口中的第一格显示；新建 Tab 正确进入内置首页。
- Android 16/API 36 Pixel 10 Pro AVD 的首页 A/B 自动验收：2/2 instrumentation 通过，`BUILD SUCCESSFUL in 13s`。真实矩阵为 A=0 收藏@840dp、B=3 收藏@840dp、C=6 收藏@440dp、D=18 收藏@440dp、E=18 收藏@280dp；覆盖无收藏居中、搜索区逐步上移、120px 最小 top、收藏 section 内部滚动、自然流回退和最后一项可达。测试使用 debug-only 隔离 Host 与合成 HTML，不读取或清理真实收藏、Tab、Cookie 和登录态。CPH2709 真机 Debug 安装因 Release 签名冲突被拒绝，未为测试卸载或清除其数据。
- 首页正式签名 Release 真机验收：`:app:assembleRelease` 单 worker `BUILD SUCCESSFUL in 2s`；CPH2709 执行 `adb install -r` 返回 `Success` 且保留原有数据，`BrowserActivity` 启动成功。安装包 `versionName=0.1.0`、`versionCode=1`，APK SHA-256 为 `838dd8761932ded7215c39ef3caa37fb4cec7e428c5c7852a5ede3a201f98ecd`，签名为 v2/1，证书 SHA-256 为 `37f16bb9529a3f78e237b11ffba3d0190132f2ec4ef925a97ddd2fea826d2a5f`。人工确认空收藏首页搜索框自身居中、Logo 位于上方且收藏区域隐藏；该证据不代表全设备矩阵已完成。
- Android 16 模拟器搜索验收：默认百度引擎将 `aibrowser_test_20260816` 跳转为 `https://www.baidu.com/s?wd=aibrowser_test_20260816`，页面实际加载成功。
- Android 16 模拟器搜索 Tab 历史验收（当时为 6 个默认引擎）：百度页显示可滚动切换区，点击 Bing 后 URL 变为 `https://www.bing.com/search?q=switch_test_20260816`，查询词保留；进入普通 GitHub 页后切换区不在控件树中，`toolbar_top_divider` 恢复为 1dp 可见分割线。
- Android 16 模拟器搜索引擎 CRUD 历史验收（当时为 6 个默认引擎）：默认目录和管理界面的新增、编辑、删除流程已验证，临时 `TestSearch` 数据已清理。Yandex 追加后的 7 项目录已由领域单元测试锁定，待下次干净安装补充紧凑列表、拖拽排序、默认选择与删除默认项的设备验收；本轮仅有定向单测/编译证据，仓储 instrumentation 因签名冲突未在设备执行。
- Android 16/API 36 模拟器网络失效验收：将 Release 包以新包名 `com.leapsea.aibrowser` 旁路安装，旧包 `com.leapsea.aibrowser` 及其 NodeLoc 数据未覆盖。`example.com` 演示规则已进入运行后开启飞行模式，面板立即显示 `Network unavailable. Automation cannot start.`，开关变为未选且禁用，`AutomationKeepAliveService` 不再存在。恢复 Wi-Fi/移动数据并确认默认网络含 `VALIDATED` 后，开关恢复可用但仍未选，任务没有自动续跑。
- Android 16 模拟器当前网页收藏弹框验收：弹框只显示当前 NodeLoc 页面的可编辑标题和 URL；首次保存后再次打开能加载已保存标题并显示取消收藏入口；将 URL 改为 `example.org/temp-current` 后正确保存为 `https://example.org/temp-current`。验收用临时收藏已删除，原有 `Latest topics - NodeLoc` 收藏保留。
- Android 16 模拟器收藏图标验收：NodeLoc 页面实际 Favicon 被压缩为 2,020-byte PNG，文件头为标准 `89 50 4e 47 0d 0a 1a 0a`，保存在应用私有 `files/bookmark_icons/`；SQLite 仅出现 `icon_path TEXT` 和相对路径。冷启动内置首页后，快捷收藏正确显示该本地图标。
- Android 16 模拟器 Via 7.2.1（`mark.via`）交互取样：确认其底栏为后退/前进/首页/Tab/菜单；Tab 入口采用仅遮罩网页区域的底部圆角面板，Tab 行高度 48dp，结构为网站图标/标题/关闭，当前标题为品牌色，面板上下各留 8dp，末行是 48dp 居中新建按钮；更多菜单采用页面遮罩和两行五列网格。本项目按该交互骨架映射现有能力，没有复制 Via 私有实现或加入尚未支持的占位功能。
- Android 16 模拟器 Tab 面板验收：2 个 Tab 时面板高度为 160dp，地址栏与底栏保持可见；NodeLoc Favicon、首页兜底图标、当前首页主色标题和逐项关闭按钮均正确显示。新建后面板立即收起且数量从 2 更新为 3；重新打开后关闭验收 Tab，面板原地缩回 160dp 且数量恢复为 2；选择 NodeLoc 后面板收起并切换到 `https://www.nodeloc.com/`，随后已恢复原首页，未改动既有 Tab 数据。
- Android 16/API 36 正式签名 Release 标签分组验收：普通新 Tab 在当前分组内从 1 增至 2；空分组显示拖放目标且可重命名为 `Group 2_Work`；跨组显示“Only the address moves. The target group’s sign-in state will be used.”和“Don’t show again”，移动后源组消失。勾选后第二次移动不弹窗，设置页恢复后下一次移动重新弹窗。冷启动后只恢复活动分组，logcat 无 in-use Profile 删除异常或崩溃。
- Android 16/API 36 正式签名 Release 标签面板样式验收：单组和“活动组 + 空组”均以中性独立卡片显示，仅当前标签使用主色强调；数量徽标、铅笔按钮、48dp 紧凑标题/站点行、次级色关闭按钮和整体居中的底部双操作区无裁切/重叠；悬浮球不在面板控件树中。
- Android 16 模拟器新首页与更多菜单验收：内置首页隐藏悬浮球，展示白底居中搜索与轻量收藏；底栏五项边界正确。“更多”首页状态禁用“添加收藏”；进入 NodeLoc 后显示可用“编辑收藏”。首页“收藏”弹出搜索列表，点击 NodeLoc 后弹框关闭且当前 Tab 正确打开 `/latest`。
- 更多菜单图标/文案间距收口：初版 `10dp` 按 Drawable 画布计算，设备截图显示加上透明留白后视觉距离仍偏大；修正版将 `MoreMenuButton.drawablePadding` 收紧为 `6dp`，目标可见间距约 `10–12dp`。中英文关闭标签保持“关闭 Tab / Close tab”，设置按钮继续绑定 26dp 居中平顶正六边形专用资源。迁移后的定向 `ToolbarIconVectorTest` 在低并发模式下 `BUILD SUCCESSFUL in 8s`，并逐项锁定 10 个按钮 ID 与图标的一一映射；本轮未重复启动模拟器，最终光学效果以用户下一轮设备截图为准。
- CPH2709 真机 Release 收起箭头验收：旧 `Button + 文本字符`/无效 `android:src` 组合已替换为 48dp 全宽 `ImageButton`，实际显示 `ic_down_arrow`、中性色 tint、20dp 居中内容框且无裁剪。UIAutomator 读取到 `content-desc=收起更多菜单`、`clickable=true`、边界 `[24,2162][1056,2306]`（设备密度下为 48dp 高）；点击中心 `[540,2234]` 后菜单一次收起。候选 APK 为 338,984 bytes，SHA-256 `76a1299ce645c973d7e8e0b6a4ca0ffeb954a46a7a81fdf94183bbd5a9235e6f`；覆盖安装前已确认真机旧包与新包证书 SHA-256 均为 `37f16bb9529a3f78e237b11ffba3d0190132f2ec4ef925a97ddd2fea826d2a5f`，`adb install -r` 成功且未清数据。
- 地址栏下方不再展示 `AI: general` 等模型分类文案或保留额外占位；分类结果仍在内部用于匹配结构化规则。2dp 主色网页加载进度线保持紧贴地址栏底部。
- Android 16 模拟器搜索框样式验收：按钮占满搜索框内部高度并直接连接输入区域，右侧主色圆角与灰色外框贴合，无白色间隔、双边框或独立悬浮胶囊。
- Android 16 模拟器主题与进度条验收：设置页正确显示六色可滚动调色板和选中勾；选择橙色后 Activity 即时重建，返回浏览器时内置首页品牌标记与搜索按钮同步变橙。NodeLoc 加载中已抓取地址栏下方 2dp 橙色细线，完成后从控件树消失。验收后已恢复默认靛蓝主色。
- Android 16 模拟器 User-Agent 验收：设置页读到系统 WebView 移动 UA 中的 `Android 16`、`wv`、`Version/4.0`、`Chrome/134.0.6998.135` 和 `Mobile`，自动 PC 预览为 `X11; Linux x86_64` 且保留相同 Chrome 版本。不向第三方回显站点发送设备元数据，通过本机 WebView DevTools 只读 `navigator.userAgent`：开关前为移动 UA，开关后为 `X11` PC UA。新建 Tab 仍是移动 UA，原 Tab 保持 PC UA；强制停止并重启 App 后两个 Tab 仍分别恢复移动/PC UA。验收后已删除临时 Tab、关闭 PC 模式并移除本机调试端口转发。
- Android 16 模拟器规则管理验收：设置入口可打开管理页，`example.com` 规则被正确分组；关闭后摘要从 `1/1` 变为 `0/1`，退出并重新进入仍保持关闭。验收后已恢复该内置演示规则的原开启状态。
- Android 16 模拟器悬浮球单开关验收：NodeLoc 主题页只显示一个“NodeLoc 自动浏览”开关，开启后进入 75 秒阅读状态，关闭可正常停止；`example.com` 显示一个“Example 标题提取演示”开关；`example.org` 显示“暂无可用规则”且开关不在可见控件树中。验收后已关闭测试任务并返回 NodeLoc 页面。
- Android 16/API 36 正式签名 Release 后续队列验收：悬浮球面板显示 `Upcoming queue · 11`，只读弹层显示 11 项并将第一项标记为 `Up next`；停止任务后入口立即隐藏、悬浮球恢复 `AI`。验收在 75 秒帖子任务完成前停止，未触发公开回复。
- Android 16 模拟器中，已登录 NodeLoc 会话可正常打开 `/latest`、抽取候选、进入主题、停留、滚动和切换下一主题。
- Android 16 模拟器主题 103744 权限过滤验收：页面实际提示为 `This topic requires Basic User trust level to read the content. Please increase your trust level to access this content.`；其 `/latest` 列表行同时带 `read-permission-blocked` 和 `.topic-status.read-permission.no-permission`。最终 APK 实测日志为“抽取 30 条，预过滤受限 1 条，模型保留 12 条”，随后进入可读主题 `103706` 而非 `103744`；验收任务已停止并将页面恢复到 `/latest`。
- 旧实现历史证据（已替换）：Android 16 模拟器曾验证自动浏览流程内的签到 pending/安全边界与“已签到”识别；该记录不代表当前能力。当前签到已迁移到独立一次性任务，不再使用 `initialDelayMs`、`fallbackIntervalMs` 或自动浏览内的 15 分钟兜底。
- 已抓到 NodeLoc `POST /topics/timings`，包含 `topic_id`、分帖阅读时间和累计 `topic_time`；说明站点计时链路实际执行。
- 应用切到后台后，浏览器进程、持续通知和自动浏览仍运行；同一主题 9 秒内从 1524px 滚动到 2032px。
- 等级面板按“头像 -> 侧栏上箭头”实测显示 `663/3000` 分钟；相比用户提供截图的 `652/3000` 增加 11 分钟。通用 `summary.json` 在同一时刻仍返回旧汇总，因此验收必须同时保留计时 POST 和前台面板两类证据，不能假定汇总 API 实时更新。

产物位置：

```text
app/build/outputs/apk/debug/app-debug.apk
app/build/outputs/apk/release/app-release.apk
dist/aibrowser-v0.1.0-release.apk
dist/aibrowser-v0.1.0-release.apk.sha256
app/build/reports/tests/testDebugUnitTest/index.html
app/build/reports/lint-results-debug.html
```

### 11.5 GitHub Release pipeline

流水线位于：

```text
.github/workflows/android-release.yml
```

当推送名称以 `v` 开头的 Git Tag 时，GitHub Actions 会自动：

1. 安装 JDK 17、Android Platform 36 和 Build Tools 36.0.0。
2. 运行 `testDebugUnitTest`、`lintDebug` 和 `assembleRelease`。
3. 从 GitHub Actions Secrets 还原固定签名库。
4. 对 R8 Release APK 执行 `zipalign`、`apksigner sign` 和 `apksigner verify`。
5. 创建或更新同名 GitHub Release，上传已签名 APK 及 `.sha256` 校验文件。

流水线不会自动生成新证书，也不会发布 unsigned APK。这能保证后续 APK 始终使用同一签名，可覆盖升级已安装应用。

GitHub 自动发布 Release 任务仍按产品决策暂停。当前不配置 GitHub Secrets，也不修改既有线上密钥传递逻辑；后续恢复时使用 GitHub 环境变量/Secrets 注入，签名材料和配置不得进入仓库。

本地打包与 GitHub 自动发布是两条独立路径。当前已将 `sofa-tv` 的现有签名材料复制到 Git 忽略的 `local-release/`，文件权限收紧为 `0600`；仓库只提交读取逻辑和 `scripts/build-release.sh`，不会提交 Keystore 或密码。运行：

```bash
JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home' ./scripts/build-release.sh
```

脚本会强制执行 JVM 测试、Lint、R8 Release、`apksigner verify` 和 SHA-256 生成；缺少本地配置或签名产物时直接失败，不降级输出可误发的 unsigned 包。

首次使用前，在 GitHub 仓库的 `Settings -> Secrets and variables -> Actions` 中添加：

| Secret | 内容 |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | JKS/Keystore 文件的 Base64 单行内容 |
| `ANDROID_KEYSTORE_PASSWORD` | 签名库密码 |
| `ANDROID_KEY_ALIAS` | 签名 Key Alias |
| `ANDROID_KEY_PASSWORD` | Key 密码 |

macOS 生成签名库和 Base64 的示例：

```bash
keytool -genkeypair -v \
  -keystore aibrowser-release.jks \
  -alias aibrowser \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000

base64 < aibrowser-release.jks | tr -d '\n'
```

`*.jks`、`*.keystore` 和 `*.p12` 已加入 `.gitignore`。签名库和密码必须在仓库外做加密备份；丢失后将无法用同一应用 ID 覆盖升级已发布 APK。

发布示例：

```bash
git tag v0.1.0
git push origin v0.1.0
```

同一 Tag 的 workflow 重试会使用 `--clobber` 更新 Release 中的 APK 和校验文件。正式对外发布后不建议改写已发布 Tag，应创建新 Tag。

流水线不会自动改写 `versionCode` 或 `versionName`。在 `v0.1.0` 真正对外发布前，仍遵循“不为开发数据兼容频繁提升版本”的项目规则，首发保持 `versionCode=1` / `versionName=0.1.0`。从 `v0.1.0` 之后的任何可升级 APK 开始，必须显式提升 `versionCode`。

## 12. 当前验证边界

“构建成功”不等同于“后台连续运行已在真机证明”。当前尚未验证：

- Android 13+ 通知状态机已在代码和 JVM 单测中落地；授权、拒绝、不再询问和页面变化竞态仍需 API 33/34/36 设备验收。
- GitHub Secrets、线上流水线成功记录和对外下载可访问性；本地签名已验证，但尚未完成同签名覆盖安装。
- 当前只有 1 项 API 36 instrumentation smoke；它不能替代 API 26、API 33/34 通知权限、真机、NodeLoc、后台长时和多 OEM 验收。
- Android 8–16 的真机 WebView 行为差异。
- 切换 Tab 时目标页面的 `focus/blur` 与 `document.hasFocus()` 实际序列。
- App 切后台后的同步 DOM 滚动已在 Android 16 模拟器验证；长时 JavaScript 定时器、锁屏与真机行为仍待验证。
- 锁屏、熄屏、Doze 和系统省电模式。
- 低内存杀进程后的服务与 Tab 恢复。
- 小米、华为、OPPO、vivo、三星等 OEM 后台策略。
- 多 Tab 并存时的 RAM、CPU、电量和 WebView 崩溃恢复。
- 真实订阅服务的证书、公钥轮换和规则灰度发布。
- LiteRT/ONNX 模型的精度、延迟和内存占用。

## 13. 产品演进路线

本节描述中长期产品演进，不等同于首个公开测试版门禁。首发优先顺序以 [v0.1.0 发布准备文档](docs/release-readiness-v0.1.0.md) 的 R0-01–R0-07 为准；本节中不影响首发主链的能力可进入 `0.1.x` 迭代。

### P0：浏览器核心闭环

1. 使用包含 `focus/blur/visibilitychange` 探针的测试页完成多 Tab 真机验证。
2. 验证 8 个常驻 WebView 的 RAM、CPU、电量、媒体播放和输入法行为。
3. 验证 Cookie/站点数据清理的真机差异和系统 Autofill。
4. 完善下载、文件选择、站点权限和 SSL 错误 UX。
5. 在至少一台 Android 真机完成前后台与多会话恢复测试。

### P1：自动化可用性

1. 增加条件、重试、步骤超时和失败策略。
2. 增加规则调试、执行日志和敏感字段脱敏。
3. 增加订阅启停、删除、手动同步和版本回滚。
4. 增加页面变化等待、SPA 路由和 iframe 边界策略。
5. 建立规则 schema 兼容与迁移测试。

### P2：端侧 AI

1. 为 `ModelRuntime` 增加 LiteRT adapter。
2. 为 `ModelRuntime` 增加 ONNX Runtime adapter。
3. 建立模型体积、冷启动、延迟、内存和准确率基准。
4. 明确模型输入的隐私过滤和离线策略。
5. 让模型只输出结构化决策，不直接执行网页脚本。

### P3：发布与规模化

1. 配置正式签名和可重复发布流水线。
2. 完成隐私政策、前台服务声明和商店审核材料。
3. 建立 Android/OEM 设备矩阵与长期运行测试。
4. 根据团队规模评估拆分 `browser`、`automation`、`rules`、`model-runtime` 模块。
5. 增加崩溃恢复、匿名性能指标和版本迁移策略。

## 14. 明确暂不做的事项

- 不承诺普通 Android App 中的网页永不被系统暂停或终止。
- 不申请系统级悬浮窗权限。
- 不允许远程订阅执行任意 JavaScript。
- 不把 Cookie、密码、完整页面正文写入日志。
- 不在首版自建密码管理器或跨设备密码同步。
- 不在没有评估兼容性前伪造 `document.hasFocus()` 和 Page Visibility API。
- 不把当前微型线性分类器描述为通用大语言模型。
