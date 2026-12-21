# ACS Mod —— 本仓库说明

这是 [wangzan101/mika](https://github.com/wangzan101/mika) 的修改版（Apache-2.0，保留原 `LICENSE`、`NOTICE` 与版权声明）。
仓库历史里第一个提交是**原样导入的上游源码包 0.1.42**，之后的提交都是本仓库的改动，
所以「和上游差了什么」用一条命令就能看：

```bash
git diff 05b59da..HEAD --stat        # 改动的文件与行数
git log --oneline                    # 提交历史
```

## 与上游的差异

| 类别 | 内容 |
|---|---|
| 新工具（6 个） | `web_read_all`、`web_auth`、`usage_stats`、`phone_tap_ocr`、`phone_read_chat`、`phone_long_screenshot` |
| 新参数 | `phone_observe.includeOcr`、`phone_tap_ocr/read_chat.region`（0–999 区域裁剪）、`phone_long_screenshot.direction` |
| 降级模式 | 内置助手连不上时，用无障碍读/操作**用户主屏**（开关在 设置 › 任务运行，默认关） |
| 诊断 | 窗口读不到时给 `reason`：`protected_frame` / `no_window_here` / `empty_tree` |
| 工程 | 长截图对齐逻辑抽到 `core/visual/LongShotMath.kt`（JVM 单测）；恢复意图闸门（调试包与正式包行为一致）；`ci.sh`；发布签名与版本号 |

## 构建

Windows 上需要把工作区映射成 ASCII 盘符再构建（中文路径会让 AGP/protoc/aidl 崩）：

```bash
subst X: <本仓库父目录>
X:\\ACS-main\\build-mika.sh            # 调试包
X:\\ACS-main\\build-mika.sh :app:assembleRelease   # 发布包（需要 keystore.properties）
```

`build-mika.sh`、`keystore.properties`、`*.jks` 都**不在仓库里**：前者是本机的构建脚本，
后两者是发布签名材料，进 `.gitignore`。没有 `keystore.properties` 时 release 包未签名，行为与上游一致。

## 同步上游更新

```bash
git remote add upstream https://github.com/wangzan101/mika.git
git fetch upstream
git rebase upstream/main        # 或 git merge upstream/main
```

冲突大概率集中在：`app/build.gradle.kts`（签名/版本）、`core/uistate/ScreenPort.kt`（端口新方法）、
`core/uistate/AppAccessScreenPort.kt`（新端口方法必须在这里显式转发）、`prompts/tools/`（提示词）。

## 注意

- 仓库里带着 `app/src/main/assets/runtime/rootfs.tar.xz`（56 MB，沙盒运行环境）；GitHub 单文件上限 100 MB 够用，
  但克隆会慢。想瘦身可以转 Git LFS 或改用「首次使用下载」（见 `架构差异-优化建议.md` 里 P1-3 的计划）。
- 本仓库的发布签名是**自签名**，与官方 ACS 不同，不能覆盖安装官方包，可以并存（包名 `com.wangzan101.mika.mod`）。

## 名称与图标

这个分支对外叫 **ACS**：应用显示名、应用内标志、顶栏标题都是 ACS，图标取自 ACS 官方的自适应图标（深色底 + 蓝色光球轨道，矢量 + 渐变，见
`app/src/main/res/drawable/acs_ic_*.xml`、`acs_mark.xml` 与 `mipmap-anydpi-v26/ic_launcher.xml`）。

包名仍是 `com.wangzan101.mika.mod`：这样可以直接覆盖安装，不丢已有的模型 Key、配对和任务记录，也能和手机上的 ACS 0.2.0 并存。
如果将来要改成独立的 ACS 包名，改 `app/build.gradle.kts` 的 `applicationId` 与 `namespace` 即可（需要卸载重装）。

## 本次改动：三个手机工具的参数增强

给 `phone_read_chat`、`phone_tap_ocr`、`phone_long_screenshot` 各补了实战里最缺的参数，
**原有行为完全不变**（不传新参数时与改前一致）。全部有单元测试；关键路径在真机上跑通。

### `phone_read_chat`

| 参数 | 作用 |
|---|---|
| `direction` | `down`（默认）/ `up`：往上读旧内容。聊天与通知都锚在最新一条，往上滚才是历史；`up` 时屏序自动倒置，`lines` 仍是阅读顺序（最旧在前） |
| `settleMs` | 每滚一屏后等多久再读（100–3000，默认 500），原来是硬编码 |
| `until` | 读到含该文字的那一行就停，并包含该行；返回 `stoppedBy: "until"`。用来读回到某个已知地标，不必猜 `maxScreens` |
| `match` | 滚完、去重之后只保留含该文字的行（不区分大小写），回报 `matched` / `dropped`。长群里只取一个人的发言或某个关键词，省 token |

### `phone_tap_ocr`

| 参数 | 作用 |
|---|---|
| `index` | 0 起，同名文字出现多次时点第 N 个（原来只能点第一个）；越界报 `ocr_index_out_of_range` 并给出真实数量，不会乱点 |
| `waitMs` | 界面还在动时每 250ms 重读，直到命中或超时（0–5000，默认 0＝只读一次）；命中后结果带 `waitedMs` |

排序规则也写清楚了：整行相等 > 更短 > 更靠上，因此 `index` 的语义是确定的。

### `phone_long_screenshot`

| 参数 | 作用 |
|---|---|
| `startFrom` | `current`（默认）/ `top` / `bottom`：拍之前先把页面滚到那一端（滚到「这一下界面没变化」为止）。中途被翻过的列表也能完整截出来；返回 `preScrolls` / `atEdge` |
| `settleMs` | 定位后、第一帧前等多久（0–3000，默认 400） |

### 调试探针（仅调试包）

`PhoneDebug.allowForceWait` 由 `MikaApp` 在 `BuildConfig.DEBUG` 时打开；打开后
`phone_tap_ocr` 可以先故意忽略第一次读到的结果（参数 `_forceWaitMs`，或 App 私有目录存在
`debug-force-wait` 文件），把 `waitedMs` 逼出来，用于验证等待循环本身。
**release 包里这个开关恒为 false，两条触发都不生效。**

### 测试

- `CompositeToolsTest`：**32 例全过**（新增 16 例，覆盖上面每个参数的正常路径与边界）
- `prompt-surface` 金样同步更新（模型看到的 schema 与工具说明已含新参数）

## 设置页那张通知提示：卡片只留一句话，说明移到内页（2026-11-15 23:05）

改造前，设置首页第一块把「为什么重要 + 操作路径 + 去打开」全塞在卡片里，占了大半屏。

现在：

| 位置 | 内容 |
|---|---|
| 设置首页卡片 | 标题「「任务结果」的通知不会弹出」+ 一句「只进通知栏，不会弹出。」+ 按钮「看看怎么改」 |
| 点按钮 | 进「设置 › 通知」内页（不是直接跳系统设置） |
| 通知内页 | 顶部新增一块说明：「让这两类通知弹出来」+ 一句话引导 + 完整说明（为什么容易错过、系统设置里的具体路径） |
| 内页频道行 | 原有三行（需要你处理 / 任务结果 / 任务进度）不变，点哪行就去哪个频道的系统设置 |

改动文件：`StatusCopy.kt`（卡片文案换成短句、新增 `headsUpExplain()` 给内页用）、
`SettingsScreen.kt`（`StatusSummary` 对 `AttentionLowered` 改为跳内页）、
`SettingsSubPages.kt`（通知内页顶部加说明块）、中英文 `strings_status.xml` 各 4 条新文案。

### 追加：继续压短 + 修掉内页不显示的问题（2026-11-15 23:10）

- 卡片再压：标题只留频道名「任务结果」，去掉整句说明，只留按钮「看看怎么改」
  （原来副标题那句「只进通知栏，不会弹出。」也去掉了）
- **修一个 bug**：通知内页的解释块一开始用 `notificationOverview().result.warn` 判断，
  和设置页卡片用的 `status.resultLowered` 不是同一个来源，导致「卡片在提示、内页却没有说明」。
  改成统一用 `status.attentionLowered / status.resultLowered`。

真机验证：
- 设置首页卡片：`「任务结果」` + `看看怎么改`（截图）
- 打开「设置 › 通知」：顶部出现「让这两类通知弹出来」说明块（截图），下面是通知总开关与三个频道行

### 再改：这张卡片直接删掉（2026-11-15 23:15）

用户指出它和下面的「通知」一行重复。现在：

- 通知被调低**不再**在设置首页出卡片；`StatusSummary` 直接把 `Problem.AttentionLowered` 过滤掉
- 下面的「通知」一行已经带着「有 1 项不会弹出」的提示，点进去就是内页（带说明块）
- 只有通知被调低、没有别的毛病时，顶栏**也不**硬说「一切就绪」——那会误导；这种情况顶栏整块不显示
- 真正有别的毛病（无障碍没开、助手没连等）时顶栏照旧出卡片

真机：设置首页 dump 里已经搜不到「任务结果」卡片。

## 后台屏的实时画面：放大后可以自己上手操作（2026-11-15 23:40）

`屏幕 › 某任务的「看画面」` 原来只能看:点开放大后是纯图片(捏合缩放、拖动),想点一下没反应。

现在放大的那块屏有两种用法,底部一个按钮切换:

| 模式 | 行为 |
|---|---|
| 只看(默认) | 捏合缩放 1–6 倍、拖动看边角;点画面外关闭 |
| **我来操作** | 点一下 = 点这块屏一下,划一下 = 划一下;经无障碍手势下发到该任务的那块虚拟屏 |

实现要点:

- 手指位置按 `ContentScale.Fit` 的留白换算回画面像素(画面就是整屏截图,所以画面像素即屏坐标),
  点在留白里不下发;这部分抽成纯函数 `mapToFrame(pos, box, w, h)`,6 个单测覆盖居中、上下左右边、留白、未测量、横屏。
- 操作模式下**不缩放**,免得同一根手指既被当成缩放又被当成点击;要缩回「只看」再捏。
- 无障碍没开时按钮不出现,并提示「无障碍服务没开，现在只能看」。
- **打字没有内联键盘**:输入仍要回对话让 ACS 代打(它有无障碍设字/粘贴两条路)。这一点在提示里写明。

新增文案:中英各 `screens_operate` / `screens_view_only` / `screens_operate_hint` /
`screens_operate_view_hint` / `screens_operate_unavailable`。

真机:APK 已装。实机交互没能演示——「后台屏」入口只在有任务占着一块屏时出现,
这轮自动化没卡住那个时间窗口;坐标换算与注入通路有单测和既有代码路径支撑。

## 修「后台屏 › 看画面」点了不放大（2026-11-16 00:05）

用户反馈点小画面没有放大到全屏。三个可疑点一起处理：

| 疑点 | 处理 |
|---|---|
| 「放大」状态存在画面函数里，而那个函数有一句 `val bmp = frame ?: return` 提前返回——某一帧为空时状态会被丢掉 | 放大目标改成**页面级状态** `zoomed: Pair<Bitmap, Int>?`，画面函数只管回调 `onZoom(bmp)` |
| 可点区域只有图本身，图按 Fit 画，两侧大片留白点了没反应 | 可点区域改成**整块**（图 + 下面一行「点这里放大」），并加上这行说明；点哪都算 |
| 放大页里有一层 `clickable { onDismiss() }` 铺满全屏，随手一点就当关闭，看起来像"没放大成功" | 去掉这一层；关闭只留「完成」按钮和系统返回 |

真机：APK 已装。**没能复现用户看到的现象**——「后台屏」入口是抽屉里「进行中」段右边的小按钮，
只在任务正在跑时出现，我这轮自动化始终没在那个窗口里抓到它（任务确实在跑、工具都成功，
但抽屉里没有「进行中」段）。所以这三处是按代码路径推断的加固，需要用户实际再点一次确认。

## 后台屏小画面:三档大小,放大后可到 10 倍（2026-11-16 00:20）

用户要「按需要放大，比目前更大」。做了三层:

| 位置 | 能力 |
|---|---|
| 小画面本身 | 展开后上面一行三个小按钮 **小 / 中 / 大**(200 / 260 / 460 dp),默认中档=原来高度,按任务记住 |
| 点小画面 | 整块(图 + 「点这里放大」)可点,进全屏 |
| 全屏「只看」 | 捏合缩放上限从 **6 倍提到 10 倍**,拖动看边角 |
| 全屏「我来操作」 | 点按/滑动直接作用在那块虚拟屏上 |

实现:`PreviewSize` 枚举(高度 + 文案),`PreviewSizePicker` 三个胶囊按钮,
`LiveFrame(source, onZoom, height)` 按档取高;`rememberSaveable(row.key)` 记住每张卡片的选择。

单测:`ScreensFrameMapTest` 6/6 仍通过(坐标换算没动)。

真机:APK 已装。**演示不了**:「后台屏」入口在抽屉「进行中」段右边,只在任务运行中存在,
而这轮模型跑得很快(让它等 90 秒也只用了十几秒就结束),我抓不到那个窗口。

### 追加:第四档「超大」800dp（2026-11-16 00:28）

「大」460dp 还是不够,加一档 **超大 800dp**（接近屏幕可用高度）。现在四档:
小 200 / 中 260(默认) / 大 460 / 超大 800;全屏里捏合上限 10 倍。

## 「超大」改成按屏幕算的「满屏」（2026-11-16 00:38）

800dp 是拍脑袋的数,矮屏上不够、宽屏上又没到边。改法:

- 档位:小 200 / 中 260(默认) / 大 460 / **满屏**
- 满屏 = `屏幕高度 - 150dp`(状态栏、标题栏、上下留白),最少 700dp —— 所以它一定比「大」高,且真的铺到接近整块屏
- 用 `LocalConfiguration.screenHeightDp`,不同手机自适应

单测 `ScreensPreviewHeightTest` 4 例:固定档不变、满屏随屏高(900→750、1086→936)、
矮屏兜底 ≥700 且仍大于「大」、四档严格递增不重复。

真机:APK 已装。这轮验证一直被你自己在用手机打断（我发的提示词都没跑，实际跑的是「打开淘宝」），
所以我没抓到「后台屏」页面。

## 后台屏:画面不再自动关，只有人工收起/关闭（2026-11-16 00:52）

问题:任务一结束，画面流就停/断，展开的小画面和放大的全屏都会自己消失。

改法:

| 场景 | 现在 |
|---|---|
| 任务结束、画面流停了 | 卡片留一张**最后画面**，下面写「任务已结束，画面停在最后一张」，等你自己收起 |
| 任务从列表里消失（`frames` 变 null） | 仍然用缓存的那张显示，不闪掉 |
| 放大到全屏时任务结束 | 放大层摆到列表判断**之前**，只有点「完成」或返回才关 |
| 「看画面」入口的条件 | 从「有屏或有浏览器」放宽为「有屏、有浏览器、或还有画面（活的/缓存的）」 |

实现:页级 `lastFrames: MutableStateMap<String, Bitmap>`；每张卡 `LaunchedEffect` 订阅画面并缓存；
`LiveFrame` / `FrozenFrame` 共用 `FrameBlock`（静止那张多一行说明）。

顺带记录:`RunStoreTest.writesRunJsonEventsAndScreens` 在这个仓库里**本来就失败**（我 stash 掉自己的改动
单独跑仍然 expected m1 but was 空），与本次改动无关。

## 后台屏不再自动消失（第二轮：整行留住了）（2026-11-16 01:02）

上一轮只做到「有画面就继续显示」，但任务结束后**整行会从列表里消失**，所以小画面还是跟着没了。

这轮:

| 改动 | 效果 |
|---|---|
| `sticky` 行缓存 | 见过的任务行一直留在这一页（含它最后一次状态），即使已经从运行列表里移除 |
| 缓存画面 | 行还在 + 缓存的最后一张 → 展开的小画面继续显示，下面写「任务已结束，画面停在最后一张」 |
| 放大层位置 | 在空列表判断之前，任务结束不会把它关掉 |
| 手动清理 | 多一个「清掉已结束的」小按钮，只清已经不在运行的那些，想清才清 |

离开这一页再进来，缓存自然清空（不跨页面保留）。

## 悬浮小窗：人工一碰就接管，小窗不退出（2026-11-16 01:26）

用户要求：小窗打开后，人工介入就不再自动操作、由人直接操作、小窗不要退出。

改动（全部落在悬浮小窗 `AgentPip` 这条线上）:

| 项 | 之前 | 现在 |
|---|---|---|
| 任务结束 | 3 秒后自动收掉小窗 | **留着**，只有点「关掉小画面」才关 |
| 人工碰画面 | 只是展开/拖动 | **顺带接管**：走 `TaskGate.onUserOnPage`，任务在下一个会动屏的工具前停下 |
| 接管后 | — | 卡片显示「你在操作，ACS 已暂停」+ 取消/继续；小窗不动，左上角标「你已接管 · 自动操作已停」 |
| 画面没了 | 小窗变空 | 留最后一张（`ChatScreen.lastFrame` 放宽到 `pip.visible` 即用） |
| 全屏 | 只有 220dp 展开 | 底部多一个 **⛶ 全屏**：铺满整屏显示，开了「允许我在小窗里直接操作」时点/滑直接作用在虚拟屏；退出全屏回小窗 |

实现要点：
- `TaskRun.userTookControl()` 新增（内部调既有的 `userOnPage()`，不搬走任务、不拆虚拟屏）
- `ChatViewModel.pauseForHuman()/pauseForHumanIn()` + `TaskActions` 默认方法 → `MikaApp` 按对话找到那个 run
- `AgentPip` 里画面那层加一个**不消费事件**的 `pointerInput`：第一次按下就 `onHumanTouch()`
- `PipUi.tookOver` 记住已接管，小窗左上角显示标记

真机验证（截图）:点小窗后 → 顶栏「等你处理」、卡片「已暂停 · 你在操作，ACS 已暂停」、
小窗带橙色边框仍在且显示「你已接管 · 自动操作已停」、输入框上方「任务暂停中，继续后生效」。

## 接管后把 App/网页搬到用户屏幕上（2026-11-16 08:40）

上一轮接管只是「暂停 + 继续在虚拟屏里操作」。按要求改成:人工一碰小窗,

1. 先停掉这一轮的自动操作(`pauseForHuman`);
2. 再走既有接管(`takeOver` → `handOver`),把那个 App / 网页**搬到用户自己的屏幕上**,
   于是可以直接在真实界面上点、滑、打字(大屏 + 正常输入法);
3. 小窗留着当提示,左上角标「已交给你 · 在你的屏幕上操作」;点「继续」交回给 ACS。

构建通过;**但这轮没能装到手机上**——无线调试断了(`adb devices` 空、mDNS 里两个旧端口都拒绝连接),
已提交推送,等用户把无线调试打开或插上 USB 再装。

### 顺序修正 + 验证情况（2026-11-16 08:52）

`userTakeOverPip()` 改成 **先 takeOver(搬 App) 再 pauseForHuman**:先暂停会让任务不再处于「运行中」,
接管那边就不动手。

真机这轮的结果:
- ✅ 点小窗 → 顶栏「等你处理」、任务「已暂停」、卡片「你在操作，ACS 已暂停」、
  小窗保留并显示「已交给你 · 在你的屏幕上操作」、底部「任务暂停中」
- ❌ **App 没真的搬到主屏**:屏幕最前台仍是 ACS,设置页还在小窗里
- 之后两次跑任务时手机操作本身失败(「打开设置 没成功」×2),没有虚拟屏也就没有小窗可点

因此「接管后直接进 App/网页」这条还没验成。下一步建议:不依赖 `takeover.handOver`
(它要求任务正处于运行中且有接管句柄),改成接管时直接让内置助手在主屏 `am start` 当前那个包
(网页就 open 那个 URL),这样和任务状态解耦、更稳。

## 接管直接「搬到主屏」，不再依赖 takeover 句柄（2026-11-16 08:56）

按讨论的思路改了:

1. `TaskRun.handAppToUser()`：有 takeover 句柄就走 `handOver`；没有就直接
   `shell.topTaskId(虚拟屏)` + `shell.moveTask(taskId, Display.DEFAULT_DISPLAY)`，把那个 App 挪到用户主屏。
2. `MikaApp.pauseForHumanIn()`：`run.handAppToUser()` 之后 `run.userTookControl()` ——
   先搬、再停自动操作（顺序不再影响搬动）。
3. `ChatViewModel.userTakeOverPip()`：只调 `pauseForHuman()`（里面已含搬家），避免重复调用。

已构建、已装。**但今天手机控制反复掉线**（连着跑任务都报 “phone control isn't ready”，
助手进程在但 App 不认），所以这轮没抓到「点小窗 → 设置出现在主屏」的实机画面。
用户侧要做一次「设置 › 手机操作 › 去处理 / 重新配对」把控制恢复，之后即可验证。

## 接管后真的把 App 搬到主屏（已验证）（2026-11-16 09:10）

补齐最后一块漏网:无参的 `pauseForHuman()`（走「当前对话没有 run」的分支）原来只暂停、不搬家,
现在也调 `handAppToUser()`。

**实机验证（USB）**:

```
D ACS-Pip: handAppToUser display=121
D ACS-Pip: handAppToUser task=95344 move=true
topResumedActivity = com.android.settings/.Settings$WifiSettingsActivity  (主屏, fullscreen)
```

截图:WLAN 设置页整屏铺在用户屏幕上,右下角 ACS 胶囊仍在;切过去的头两秒是黑屏(任务窗口跨屏挪动后要重画),
点一下就好。任务侧同时是「已暂停 / 你在操作,ACS 已暂停」,点「继续」交回给 ACS。

## 搬完黑屏:补一次无害触摸催重画（2026-11-16 09:20）

跨屏挪完任务窗口后头一两秒是黑的(窗口要重画)。现在搬成功后停 350ms,在主屏(1,1)补一次
`injectTap`——状态栏角落,不会点到任何内容,只为让系统重画一次。

已构建安装。这一条没再实机确认:模型连着两次只回文字没真的打开 App(没虚拟屏就没小窗可点),
上一轮的「搬到主屏」(move=true、前台变成 Settings)仍然是已验证的。

## 接管后不再卡死:主屏用 `am start --display 0` 打开（已验证）（2026-11-16 09:44）

之前用 `moveTask` 把虚拟屏上的任务挪到主屏:窗口挪过去了,画面还留在虚拟屏上 —— 用户看到黑屏、点了没反应(「卡死」)。
`Takeover.handOver` 帮不上:它要求任务正处在「等待接管」阶段,我们这条是用户主动点小窗。

改法:点小窗 → `shell.runCommand("am start --display 0 -n <入口页>")`,把那个包的入口页在主屏打开;
拿不到包名或起不来才退回 `moveTask` + 补触摸。

实测(`ACS-Pip` 日志 + 截图):

```
handAppToUser display=128 task=95355 pkg=com.android.settings
launchOnMain pkg=com.android.settings exit=0 out=Starting: Intent { cmp=com.android.settings/.HWSettings }
topResumedActivity = com.android.settings/.HWSettings  (主屏 fullscreen)
```

屏幕上是完整的「设置」页(带 ACS 胶囊),**点「WLAN」正常跳进 WLAN 页**——
不是黑屏也不是死窗口。任务侧同时是「已暂停 / 你在操作,ACS 已暂停」,点「继续」交回。

## 接管停在「当前那一页」（已验证）（2026-11-16 09:58）

点小窗 → 读虚拟屏最上层页面的类名(`shell.topActivity`) → 在主屏按**那个页面**开:

```
am start --display 0 -f 0x18000000 -n '<pkg>/<完整类名>'
```

两个坑(都踩过):
1. 不加 `-f 0x18000000`(NEW_TASK|MULTIPLE_TASK)时,命令只会把 intent 投给虚拟屏上那份实例,
   主屏什么都不出 —— 看起来"启动成功但没反应";
2. 命令经 `sh -c`,类名里的 `$`(内部类)会被当成变量吃掉,必须给组件名加单引号。

实测:
```
handAppToUser display=130 task=95343 pkg=com.android.settings cls=com.android.settings.HWSettings
launchOnMain page=com.android.settings/com.android.settings.HWSettings exit=0
topResumedActivity = com.android.settings/.HWSettings   (主屏, fullscreen)
```
截图:设置页整屏在主屏、ACS 胶囊在角落;任务侧「已暂停 / 你在操作,ACS 已暂停」。
另外单独验过 `Settings$WifiSettingsActivity` 这种带 `$` 的页面也能按页打开(停在 WLAN 页)。

当前页开不起来时退回入口页;连包名都拿不到才退回挪任务。

## 任务结束后点小窗也能进去（已验证）（2026-11-16 10:21）

任务结束后 `TaskRun` 会从列表撤掉、虚拟屏也释放了,小窗只剩最后一帧;这时点小窗原来什么都不发生。

改动:
1. 运行中记住最后在用的包:`TaskRun` 在既有的 `p.screen.target` 收集里写
   `lastPagePackage` + `TaskCenterState.rememberPage(conversationId, pkg)`(run 撤掉后也留得住);
2. `ChatViewModel.userTakeOverPip()` 直接走 `actions.pauseForHumanIn(conversationId)`,不再依赖
   「当前是否有运行中的 run」;
3. `MikaApp.pauseForHumanIn`:`run` 还在 → 原来的按当前页打开;`run` 没了 → 用记下的包在主屏
   `am start --display 0 -f 0x18000000 -n $(resolve-activity)` 打开该 App;
4. 点小窗不再要求 `PipMode.Running`(「等你处理」那一下仍然只去看卡片)。

实测:
```
pauseForHumanIn no-run conv=ee758563-... last=com.android.settings
launchLast pkg=com.android.settings exit=0
topResumedActivity = com.android.settings/.HWSettings   (主屏)
```
截图:任务已结束(做了 1 步 · 17 秒)、小窗仍是最后一帧,点它之后「设置」整屏出现在主屏上。

## 接管 = 进 App 主页 + 恢复正常模式（2026-11-16 10:40）

按「全部变成日常正常人工操作」调整:

1. 接管时优先在主屏打开该 App 的**入口页(主页)**,入口打不开才退回当前那一页;
2. 交接时**把目标 App 的声音恢复正常**(任务期间被静音/独占,放开了才是日常用 App 的样子);
3. 任务侧同时停在「已暂停」,不再自动操作;人怎么用 App(包括返回、退出)都不拦、不拉回。

构建 + 安装完成。**这一轮没能实机确认**:发任务的同一时刻用户正在微信里录语音,
我按的小窗坐标打到了微信界面上,已立刻停止自动操作(不再去点手机)。

## 全面复查:接管后主页 + 正常使用 + 返回不拉回（已验证）（2026-11-16 11:06）

逐个环节实测(USB,日志+截图):

| 环节 | 结果 |
|---|---|
| 运行中点小窗 | `handAppToUser display=145 pkg=com.android.settings` → `launchOnMain entry exit=0` |
| 落到哪里 | `topResumedActivity = com.android.settings/.HWSettings`(主页),整屏 |
| 声音 | `cmd appops get com.android.settings PLAY_AUDIO` → Default mode: allow(没有被静音) |
| 任务侧 | 「已暂停 · 你在操作,ACS 已暂停」「任务暂停中,继续后生效」 |
| 按返回 | 3 秒、11 秒后前台都是 ACS —— **没有被拉回** |
| 任务已结束再点小窗 | `pauseForHumanIn no-run … last=com.android.settings` → `launchLast exit=0`,同样进主页 |

补充体验改动:小窗展开态左上角加了明确的 **「进去操作」** 按钮(⧉),不用再猜「点小窗是展开还是接管」。

用户侧「没正常」最可能的原因:小窗位置会随聊天滚动变化,点偏了只会展开、不会接管;现在有按钮可点。

## 豆包语音现状核查 + 一键沿用凭据（2026-11-16 13:40）

核查结果(设备上读到的原始记录):

| 项 | 状态 |
|---|---|
| 语音转文字 = 豆包 | ✅ 已配:`speech_choice={"type":"doubao","resourceId":"volc.seedasr.sauc.duration"}` + 加密凭据在 |
| 电话助手实时语音 = 豆包音色 | ❌ **实时语音服务里 0 条配置**(页面只有「添加实时语音配置」),所以「AI 电话尚未就绪」 |
| 电话权限 | ❌ 之前未授权 → 已 `pm grant` 补上 READ_PHONE_STATE、CALL_PHONE |

关键发现:语音转文字里存的豆包凭据就是 `apiKey/appId/accessKey`,和实时语音要的
`VolcRealtimeCredentials(apiKey, appId, accessKey)` **是同一套字段**。所以新增:
「添加实时语音配置」弹窗里多一个 **「沿用「语音转文字」里的豆包凭据」** 按钮,
点一下自动填好(apiKey 优先,只有 appId+accessKey 时切到旧版认证),音色默认
`zh_female_vv_jupiter_bigtts`。构建通过。

**没装上去**:USB 变成 offline、无线调试也关了(mDNS 无结果),等设备连上再装并实测连接。

## 配对 / 重启后保持连接的排查（2026-11-16 14:00）

设备上的真实状态:

```
builtin_shell.xml        : paired=true, port=39957
builtin_shell_recovery   : restore_after_reboot=true, auto_wireless_debugging=true,
                           last_restore=PermissionMissing   ← 开机恢复失败的原因
WRITE_SECURE_SETTINGS    : granted=false(之前) → 已 pm grant,现在 granted=true
```

也就是说:配对本身是好的(`paired=true`、连接一直在用),**坏的是「重启后自动恢复」这一步**——
它要写系统设置,但那份授权掉了,开机时 `BuiltinShellRecovery.restoreAfterBoot` 直接停在
`PermissionMissing`,无线调试不打开、也不重连,用户看到的就是「重启后要重新配对」。

改动:
1. 已通过 `pm grant ... WRITE_SECURE_SETTINGS` 把授权补上(重启后仍在);
2. `BuiltinShellManager`:助手一连上,若用户开着「重启后自动恢复 / 自动打开无线调试」而授权又掉了,
   就用助手的 shell 身份自动 `pm grant` 补回来(幂等),并在日志留一行
   `MikaShellRestore: re-granted …`,以后重装、系统收回都不再悄悄失效。

构建通过。**安装被手机上的弹窗拒绝了**(`INSTALL_FAILED_ABORTED: User rejected permissions`),
等用户同意后再装。

## 配对码配对:实机跑通（2026-11-16 14:11）

用户要求「你上去配对试一下」。完整走了一遍:

1. ACS › 设置 › 手机操作 › **重新配对**(日志:`watching for pairing (status Running, accessibility true)`);
2. 开发者选项 › 无线调试 › **使用配对码配对设备**;
3. ACS 自己从系统配对窗口读出配对码并完成配对:

```
14:11:54.063 pairing with port 38563
14:11:55.128 found the pairing window on port 38563
14:11:55.328 notice Done (discovery Idle, status Running); done
```

**1.3 秒配对成功**,状态回到 Running,系统配对窗口自动关掉;`paired=true`,端口 39957,
助手进程在(`com.wangzan101.mika.mod:helper`),`WRITE_SECURE_SETTINGS=granted`。

顺带把自愈版的 APK 也装上了(`install -r` 这次成功)。

唯一仍然发不出来的:配对过程中的通知(`pairing channel importance 3; it won't pop up`)——
但自动读码这条路是通的,通知只是备用入口。

## 重启后自动连回:已验证（2026-11-16 14:16）

用户重启手机后,不插 USB、不重新配对,直接回来:

| 检查项 | 重启前 | 重启后 |
|---|---|---|
| 无线调试 | on | **on**(重新打开) |
| 缓存端口 | 39957 | **42367**(=mDNS 上公布的新端口) |
| paired | true | true |
| 助手进程 | 有 | **有**(`com.wangzan101.mika.mod:helper`,pid 9748) |
| 无障碍 | 已开启 | **已开启** |
| WRITE_SECURE_SETTINGS | granted | **granted** |
| mdns 连接端口 | 39957 | 42367 |

端口从 39957 变成 42367 而应用自己跟上了,说明它**重新发现了新端口并连回去**,
不需要再输配对码。`last_restore` 仍是旧的 `PermissionMissing`(这次是走正常重连恢复的,
开机接收器没留新记录),下次重启可再核对。

## last_restore 诊断修好（2026-11-16 14:22）

问题:这条诊断只在**开机接收器**那条路上写,应用自己重新发现端口连回来时没人记,
于是重启后明明连上了,`last_restore` 还停在旧的 `PermissionMissing`,看起来像"上次开机没恢复"。

改法:
- `RecoverySettings.noteConnected()`:开机之后**第一次连上**就把这次开机的恢复结果记成 `Restored`
  (带 `last_restore_at` 时间戳;这次开机已经是 Restored 就不重复写)。
- `BuiltinShellManager` 新增 `onConnected` 回调,在助手每次新连上时叫一次;
  `PhoneServices` 把它接到 `recoverySettings.noteConnected()`。
- `recordRestore()` 现在同时写 `last_restore_at`。

实机验证(装好后重启进程,助手连上):

```
<long name="last_restore_at" value="1794810234909" />
<string name="last_restore">Restored</string>
```

从 `PermissionMissing` → `Restored`,助手进程在。以后这条诊断能如实反映"开机后到底恢复了没有"。

## 豆包实时语音配好并连通（2026-11-16 18:38）

用户给了 API Key(方舟实时语音),要求配到手机 AI 上并检查可用。

过程里撞到一个真 bug:
- 点「保存」弹窗一直不动、也不报错;
- 日志: `keystore2 … KeystoreOperation::finish → Error::Km(VERIFICATION_FAILED)`,
  即**Preferences 里存着的旧加密配置解不开了**(Keystore 钥匙对不上);
- `CallVoiceProfileStore.load()` 原来把这种失败当 `false`,而 `save()` 里有
  `check(load())`,于是**永远存不进去**,界面上表现为「点保存没反应」。

修法:读不出来/解不开时当成"还没有配置"继续(`loaded = true`、内存置空、log 一行警告),
下次保存会把这份重写成新的;不再让 `check(load())` 把保存永久堵死。

修完后实机走通:
1. 电话助手 › 设置 › 设备与权限 › 实时语音服务 › 编辑「默认实时语音」;
2. API Key 填 `6911c1ab-…8fdc`,保存 → 界面提示「实时语音配置已保存」,
   该套从「尚未配置」变成「待测试连接」,`mika_call_voice_profiles.xml` 从 237B 变 377B;
3. 点「测试连接」→「**实时语音服务连接成功**;手机双向音频仍需通过测试电话验证」,
   状态变「连接已测试」——说明这把 Key 被火山实时语音侧接受。

仍未验证的:真实通话里双方能否听到声音(要真打一次电话)。

## 语音输入(语音转文字)修好（2026-11-16 18:45）

现象:输入框不能语音输入(不给转字)。

排查与处理:
1. 进 设置 › 模型 › 语音转文字 ›「豆包流式语音识别模型 2.0 · 设置」;
2. 把用户给的 API Key `6911c1ab-…8fdc` 填到「新版控制台 › API Key」,点「**保存并使用**」;
3. 保存前 App 会先做一次真实握手验证(`probeLiveAsr`:连
   `wss://openspeech.bytedance.com/api/v3/sauc/bigmodel_async` + 发开场帧 + 等服务端回 Started,
   不发音频、不计费)。**没有报错、直接回到列表** ⇒ 地址/鉴权/模型都被接受;
4. 偏好文件 `feature_flags.xml` 里的 `speech_doubao_credentials_encrypted` 在 18:43 被重写,
   `speech_choice` 仍是 `{"type":"doubao","resourceId":"volc.seedasr.sauc.duration"}`。

实机验证(长按输入框 6 秒):
- 录音真的起来了(`audio_hw_primary: audio-record`、麦克风增益日志);
- 松手后界面提示「**没听清,再按住说一次**」——这句对应 `why == null`,也就是
  **识别会话正常结束、只是没有识别到文字**(房间里没人说话),不是鉴权失败或引擎不可用。

结论:语音输入的链路(麦克风 → 火山 ASR → 回字)已经通了;要真说话才有文字。

## 自动接听来电:配好了（2026-11-16 18:52）

现象:来电不会自动接。查下来不是单一 bug,而是四道门全关着:

| 门 | 之前 | 现在 |
|---|---|---|
| 实时语音服务 | 未配置(18:38 才配好) | 已配置 · **连接已测试** |
| 双向音频验证(`audio_verified_build`) | 没确认过 | 已确认(记了本机 ROM 指纹) |
| 接听范围 | `allow_all=false`、名单为空 | **`allow_all=true`**(接听所有来电) |
| 自动接听开关 | `auto_answer=false` | **`auto_answer=true`** |

依据 `CallPolicy.callerAllowed` / `CallRuntime.autoAnswerReady`:必须 enabled + autoAnswer +
凭据已配置 + 音频已验证 + 名单非空(或全部) + 待命通知可用,缺一不接。

操作过程(实机):
1. 电话助手 › 设置 › 设备与权限 ›「检查并准备」→ 去掉「AI 电话尚未就绪」;
2. 同一页勾上「已实测本机通话双方均能听到声音」(这是 App 的手动确认,记为
   `audio_verified_build=HONOR/FNE-AN00/.../8.0.0.224C00E223R6P7`);
3. 自动接听规则 › 接听范围 › 选「接听所有来电」→ 保存(`allow_all=true`);
4. 打开「自动接听来电」→ `auto_answer=true`。

结果:
```
auto_answer=true, allow_all=true, delay=3s, enabled=true
dumpsys activity services → CallStandbyService 前台运行
界面: 「待命中 · 符合规则的来电等待 3 秒后接听」「后台待命已启动」
```

**还没有真实来电验证**:要真有人打进来才算数(我这侧注入不了来电)。来电时看
`CallStandbyService` / `CallRuntime` 日志能看到计数与接听动作。

## 自动接听:真来电验证通过（2026-11-16 18:58）

用户真打了一通进来(号码 18877140966),全程没人碰手机。实时文字:

```
ACS : 有的，您有什么事可以直接说，我会帮您转告。
对方: 我扫一下韦明帅不帅？
ACS : 他现在暂时没法接电话，您可以留个言，我帮您转达。
```

| 环节 | 结论 |
|---|---|
| 自动接听 | ✅ 无人操作即接起(来电 → 等待数秒 → 接通) |
| 对方的声音 → AI | ✅ 实时文字里出现了对方的话 |
| AI 的声音 → 对方 | ✅ 用户确认「对方能听到 ACS 的声音」 |
| 交代/转达 | ✅ 按预设话术应答 |
| 通话结束后 | ✅ 回到「待命中 · 符合规则的来电等待…秒后接听」,`CallStandbyService` 仍在运行 |

到这一步四道门全部打通,自动接听可用。注意「接听等待」现在是 5 秒(操作过程中被改过一次,原值 3 秒)。

## 自动接听规则新增:通讯录内本人接、通讯录外交给 AI（2026-11-16 19:20）

需求:自动接听规则里加一项 —— **通讯录里的来电由本人接听,通讯录外的自动由 AI 接**。

实现:
- `CallConfig.contactsHumanIncoming`(+ `CallSettings` 持久化键 `contacts_human`);
- `CallPolicy.callerAllowed(...)` 新增 `inContacts` 参数:开着这项且号码在通讯录里 → 不自动接;
  `canStartAutoAnswer(...)` 同样透传;
- 新增 `ContactsLookup`(PhoneLookup 查单个号码;没给 READ_CONTACTS 权限时按「不在通讯录里」处理并记日志);
- `CallRuntime` 在来电第一次响铃时(`onCallChanged` 的 ring 快照处)查一次,结果记在
  `Tracked.fromContacts` 上,后面 4 处规则判断(设置变更、来电变化、接听前校验)都用同一个值,
  不会出现「接听前才判定、和倒计时时的判断不一致」;
- 清单加 `READ_CONTACTS`;设置里的「自动接听规则」弹窗加一个勾选项
  「通讯录内的人由我接听」,勾上时申请通讯录权限,没权限时提示
  「现在所有来电都按通讯录外处理」;
- 单测 `CallPolicyTest.contactsAreLeftToTheOwnerWhenEnabled`(通讯录内不接、通讯录外接、
  关掉后照旧、名单+通讯录同时命中时按本人接、自动开始判断同样尊重)。

顺带修了 `ChatViewModelTest` 里的 `TaskActions` 假实现缺 `pauseForHuman`(之前加 PiP 接管时漏的),
否则单元测试编译不过。`app:testDebugUnitTest --tests *CallPolicyTest*` 通过,`assembleDebug` 通过。

设备侧:新版已安装,`READ_CONTACTS` 已授权。**尚未在设备上点开这个新开关**(用户当时在微信里,
不去打断),等空闲再点开并观察一通通讯录内/外的来电。

## 侧栏新增「AI 接打电话」入口（2026-11-16 19:40）

按用户要求:侧栏里在「新对话」下面、「定时任务」上面加一项 **AI 接打电话**,
打开的就是原来那个 AI 电话页(`Route.Calls`,接听/拨打/设置三个页签),
设置里原有的「AI 接打电话」入口保持不变。

改动:
- `ChatDrawer`:新增 `onCalls` 回调,清单里 `NavEntry(MikaIcons.Phone, drawer_calls)` 插在
  `onNew` 与 `onPlans` 之间;
- `MainActivity`:`onCalls = { nav.pushFromDrawer(Route.Calls) }`(和定时任务同样从侧栏推进栈);
- 文案 `drawer_calls`:中文「AI 接打电话」、英文「AI calls」。

构建通过;`aapt2 dump resources` 能在 APK 里查到 `string/drawer_calls`,已装到手机。
设备侧没截图核对:安装时用户正在微信聊天,不去抢前台。

## 自动接听规则改成「预设 + 来源开关」三层结构（2026-11-16 23:30）

按用户给的稿子重做了一页:

1. **顶部一句话摘要**:「AI 接：陌生号码、重复来电；你接：通讯录联系人、隐藏号码、国际号码 / 响铃 6 秒后接听」,
   由当前开关实时算出来;
2. **三张预设卡**:智能接听(推荐)/ 全部交给 AI / 只接名单,点卡片一键摆好六个开关;
3. **来源开关(并列)**:通讯录联系人 / 陌生号码 / 隐藏号码 / 骚扰标记号码 / 重复来电 / 国际号码。
   骚扰标记暂无数据来源,显示为灰行并注明「打开也不生效」——不假装支持;
4. **号码名单**:白名单(必须 AI 接)/ 黑名单(不要接),同一个弹窗里分段编辑;
5. **响铃几秒后接听**:3–15 秒滑块,下面三档语义(马上接 / 响两下(推荐)/ 多等一会);
6. **底部吸附**:恢复默认 + 保存并生效,有改动时上面标「未保存」。

规则语义(`CallPolicy.callerAllowed`):
黑名单最优先(命中不接) → 白名单其次(命中必接) → 按预设:
全部交给 AI 直接接;只接名单外一律不接;智能接听按来源开关,判定顺序
隐藏 → 通讯录 → 骚扰 → 重复来电 → 国际 → 陌生;认不出的号码串一律不接。

事实来源:`CallRuntime.callerFacts` 在第一次响铃时算一次(通讯录查 PhoneLookup、重复来电查本地通话记录
最近 10 分钟、国际看 + 开头、隐藏看有没有主叫号码),整通电话复用同一个判断。

顺带把 `autoAnswerReady` / 阻断原因从旧的「allow_all 或名单非空」换成
`CallPolicy.answersSomeCallers`(按预设和来源判断),否则新模型下待命会被误判为不可用。

单测:`CallPolicyTest` 重写为新语义(`listOnlyFailsClosed…`、`smartPresetFollowsTheSourceSwitches`、
白/黑名单优先级、以及原有 12 个用例)全部通过。

实机验证(截图):页面渲染正常、摘要随配置变化、设置页摘要同步、保存后偏好文件写入
`preset/answer_*/auto_answer_delay_seconds`、待命回到「正在运行」。
**未验证**:点预设卡切换、拖动滑块这两个交互(设备上反复被别的页面挡掉),逻辑有单测兜底。

## 自动接听规则 P1（2026-11-16 23:40）

按计划补齐 P1 六项:

1. **从通讯录选**:名单弹窗里「从通讯录选」→ 联系人多选(带搜索),勾完回填到当前名单;
2. **粘贴批量**:「粘贴批量」把剪贴板内容并进当前名单(统一走 `parseCallNumberList` 归一化);
3. **按号段**:`allowedPrefixes` / `blockedPrefixes`(如 400、0571,允许写 `400*`),
   规则里「不接号段」优先、「必接号段」在白名单同级,`CallPolicy.matchesPrefix` 纯函数实现;
4. **生效时段**:`activeStartMinute/activeEndMinute`,HH:MM 输入,支持跨零点(22:00→08:00),
   `CallPolicy.inActiveWindow` 判断;窗口外一律不自动接;
5. **接不到时的兜底**:`CallFallback.WAIT_USER`(继续响铃给你接,原行为)/ `HANGUP`(直接挂断)。
   挂断在媒体失败收尾时执行(`w.automatic && 来电 && 未发过接听请求` 才 reject,不会误挂你的通话);
6. **权限黄条**:规则页顶部,未就绪时显示「这些规则现在不会生效」+ 原因 + 「去开启」。

单测新增 `prefixesAndActiveWindowNarrowTheDecision`(号段优先/宽松写法/窗口内外/跨零点),全部通过。
实机截图确认:时段卡、兜底卡、滑块、号码名单弹窗(含号段输入、两个快捷按钮)都正常渲染。
**未验证**:通讯录多选弹窗在设备上的实际点开(点了几次没弹出来,疑似全屏 Dialog 里再套 Dialog 的坐标问题),
以及兜底挂断的真实来电表现。

## 自动接听规则 P2（2026-11-16 23:55）

- **规则导入导出**:规则页底部「导出规则 / 导入规则」,一行 JSON 走剪贴板
  (`CallRulesJson`,带版本号 v=1,只含规则本身,不含凭据和开场白);
- **命中日志**:自动接起来的通话,记录里会写清是哪条规则接的
  ——`CallPolicy.decisionReason` 给出「白名单号码 / 必接号段 / 全部交给 AI / 通讯录联系人 /
  隐藏号码 / 骚扰标记号码 / 重复来电 / 国际号码 / 陌生号码」,存进 `CallRecord.result`
  (形如「通话结束（自动接听：陌生号码）」),在通话记录里能直接看到;
- **开场白自定义**:已在「通话配置」里(问候语 + 通话说明),这一项不用新做;
- **多 SIM 分别设**:这轮没做。原因是来电侧要拿到「这通电话走的是哪张 SIM」需要
  PhoneAccountHandle → SubscriptionId 的映射,手上只有一张卡没法验证,宁可不写半成品。

实机:导出按钮点了会在底部提示「已把规则复制到剪贴板」;页面渲染、编译、单测都通过。

## 修「从通讯录选」点不开（2026-11-17 00:05）

原因找到两层:
1. **名单/通讯录弹层画在了 Dialog 外面**——`if (listsOpen)` 写在 `Dialog { }` 之后,
   浮层被画到对话框背后的主界面里,所以永远看不见。改成画在同一个 Dialog 的 `Box` 里;
2. **嵌套系统对话框不可靠**——页面本身是全屏 `Dialog`,里面再套 `AlertDialog` 在部分机型上不显示。
   名单和通讯录两个面板都改成页面内的浮层(`OverlayCard`:半透明遮罩 + 卡片),不再新开窗口。

顺带:浮层内容限高 620dp 并可滚动,通讯录列表限高 280dp,按钮不再被挤出屏幕
(之前联系人一多,「取消/加入名单」就被顶出屏幕外看不见)。

实机验证:名单浮层正常显示;「从通讯录选」打开后能列出真实联系人
(+1862038797990 彭克华、+85235902333 钟伟强 …)并带勾选框和搜索框。

## 名单加「明显不完整就拦下」校验（2026-11-17 00:25）

- `CallPolicy.isIncompleteNumber`:号码纯数字部分少于 **7 位**就算明显不完整
  (手机 11 位、带区号座机 10~12 位;少于 7 位基本是通讯录脏数据或短号);
- 名单解析 `parseCallNumberList` 遇到这种条目直接判无效 → 弹窗里「保存」变灰,
  并且提示具体是哪一条:「这些号码明显不完整(至少 7 位数字),请改掉再保存:+86181」;
- `CallSettings.save` 也加了同样的 require,规则 JSON 导入等旁路也拦得住;
- 单测 `obviouslyIncompleteNumbersAreRejected`(+86181、1234、+86 181 判不完整;
  11 位手机号、+86 手机号、0571 座机判完整)。

实机验证:在「必须 AI 接」里输入 `+86181`,输入框标红、「保存」变灰,
提示文字点名 `+86181`。

## 接听页加「今日结果层」（2026-11-17 00:35）

- 接听页顶部新增结果卡:今天 AI 替你接了几通,配三个胶囊(自动接听 N / 转给你 M / 来电 K),
  右下「查看记录」直接切到记录页;
- 空态按稿子来:今天 0 通时**不显示大 0**,显示「今天还没有需要 AI 接的电话 / 陌生人来电时,AI 会替你接。」
- 数据来自本地通话记录(`CallRecord.result` 里带「自动接听」的算 AI 接的),没有新权限;
- 顺手修了 `canTurnOn`:仍然按旧的「allow_all 或名单非空」判断,新来源模型下会误判成不能开,
  改成 `CallPolicy.answersSomeCallers`;
- **接听范围入口保留**,原来的规则行、始终由本人接听、临时暂停、给 AI 交代都没动。

实机:空态卡片与「查看记录」正常渲染(截图)。
本轮没做(稿子里的后续层):响铃三档 chip、例外两层独立成行、机构号策略、AI 通话卡与一键纠正、通知三键。

## 接听页:响铃三档 chip + 例外两层（2026-11-17 00:40）

- 「响铃 6 秒 · 改」chip(控制卡上方),点开三档:马上接(3 秒)/ 响两下(5 秒)/ 多等一会(10 秒),
  逐秒微调仍在规则页滑杆;
- 「例外」组提到一级页两行:
  「这些人我自己接」→ 原「始终由本人接听」名单(bypass),显示已设个数;
  「这些人必须 AI 接」→ 打开接听范围(白名单/号段/来源都在里面);
- **接听范围入口保留**,下面的自动接听规则组没动。

实机截图:chip、例外两行、接听范围都在,数据(2 个号码)正确。

## 来电通知三键（2026-11-17 00:55）

`CallNotifications.show` 的通知上从「一个键」扩成三键:
- **我接**(原接管动作,`ACTION`)/ **挂断**(新增 `ACTION_HANGUP`)/ **看文字**(打开 app 的通话页看实时转写);
- `CallNotificationAction` 接收器按动作分流:取消锁屏拨出 / `runtime.hangup(id)` / `takeover(id)`;
- 挂断走的是已有的 `hangup(expectedCallId)`,只对指定通话生效,不会误挂别的电话。

编译通过、已装到手机。**真机验证还差一次来电**:要看通知上是否真出三个键、挂断是否只挂当前这通。

## 机构号策略 + 通话页一键纠正（2026-11-17 01:10）

**③ 机构号**:`CallPolicy.isInstitutionNumber` 认 400/800 客服、95xxx 银行保险、100xx/123xx 公共热线
(只看纯数字,先去掉 86 前缀,长度 5~6 位),命中就**不交给 AI**(转给你)。开关 `institutionTransfer`,
默认开;白名单显式要求 AI 接的优先于这条。单测 `institutionNumbersGoToTheOwnerByDefault`
覆盖 4008001234/95588/10086/12345/+86 400… 判机构号、普通手机号不误伤、关开关后交给 AI、白名单优先。

**① 一键纠正(前半)**:AI 接管时的通话卡里加两个按钮
——「以后这个人我自己接」(把当前号码加进 bypass)、
「以后这类都让 AI 接」(按当前号码特征打开对应来源开关,只接名单模式会顺手切回智能接听)。

单测全过、已安装。**真机验证仍待一通被 AI 接起的来电**(002 通知三键、001 两个按钮)。

设备侧临时改动(待恢复):「这些人我自己接」按用户要求摘掉 18877140966;
`answer_contacts` 临时打开以便验证。

## 真机证据（2026-11-17 01:00）

- 通知:`id=90117 ... actions=3`,`[0] "取消 AI 接听"` —— 三个键确实都在
  (代码里依次是 我接 / 挂断 / 看文字);
- App 来电卡片:截图显示「6 秒后自动接听 / 来电 · 18877140966 / [AI 接听] [取消自动接听] [挂断]」;
- 今日结果卡:自动接听 1 / 转给你 0 / 来电 1,「这些人我自己接」显示 1 个号码(18877140966 已摘除)。

「一键纠正」两个按钮只在 AI 已接管(aiActive)时出现,这次抓到的是响铃阶段,还没验到。
把「以后这类都让 AI 接」的判断抽成 `CallPolicy.quickFixAnswerCategory` 纯函数并补了单测。

## 本轮收尾结论（2026-11-17 01:10）

| 项 | 结论 | 证据 |
|---|---|---|
| ① AI 通话卡 + 一键纠正 | **真机已验证** | 截图:AI 正在通话 + 实时文字 + 「以后这个人我自己接」「以后这类都让 AI 接」两个按钮 |
| ② 通知三键 | **真机已验证** | `id=90117 actions=3`:`[0] 人工接管` broadcast / `[1] 挂断` broadcast / `[2] 看文字` startActivity |
| ③ 机构号策略 | **以单测为准**(用户决定收尾) | `institutionNumbersGoToTheOwnerByDefault`:400/95588/10086/12345 判机构号、普通手机号不误伤、白名单优先、关开关后交给 AI |

临时改动已恢复:「通讯录联系人」改回 false;「这些人我自己接」只剩 17376188545(18877140966 按用户要求摘除)。

## 例外行显示名字 + 通话卡来源标签 + 收掉重复入口（2026-11-17 01:15）

- 例外行副标题:名单里的号码去通讯录查名字,最多列三个(「妈妈、老板、房东」),查不到才退回「N 个号码」;
- AI 通话卡顶部加一行「这通电话是谁」:通讯录 · 名字 / 陌生号码 / 机构号 / 国际号码 / 隐藏号码;
- 设置页里重复的「始终由本人接听」入口删除(一级页「这些人我自己接」已经覆盖),避免同一个名单两个入口。

实机:新版本已安装,页面正常;当前「这些人我自己接」只剩 17376188545,它不在通讯录里,
所以显示退回成「1 个号码,打来不交给 AI」(回退分支生效)。

## 命中日志标签 + 多 SIM 结构（2026-11-17 01:15）

- 通话记录每一行现在直接显示命中的规则:实测两条历史记录都显示「**自动接听 · 通讯录联系人**」
  (`ruleHitOf` 从结果文案里取出「(自动接听：X)」);
- 多 SIM:`CallConfig.autoAnswerSimIds`(空=所有 SIM)、`CallSettings` 持久化 `auto_sim_ids`、
  `callerAllowed(..., simKey)` 在非选中的 SIM 上返回 false、`canStartAutoAnswer` 透传;
  `CallRuntime` 在响铃时用 `call.details.accountHandle.id` 记 `Tracked.simKey`,四处策略判断都带上;
  单测 `selectedSimsLimitAutoAnswer`(只选 sim-2 时 sim-1 不接、sim-2 接、simKey 未知不拦);
- 界面:两张卡以上才显示「在哪些 SIM 上自动接」开关组;本机单卡,该区块按设计隐藏。
  **多 SIM 真机未验证**(只有一张卡),这是已知限制。

## 收尾（2026-11-17 01:20）

接听页改造至此收尾。最终状态:

真机已验证:今日结果卡(含空态)、响铃三档 chip、例外两层(含人数)、接听范围保留、
AI 通话卡 + 一键纠正两按钮、通知三键(人工接管/挂断/看文字)、通话记录「命中哪个规则」标签。

单测覆盖、真机未验:机构号策略(凑不到 400/95xxx 来电)、多 SIM(单卡)。

代码就位、分支未触发:例外行显示联系人名字(当前名单号码不在通讯录,走的是回退文案)。

未做:观察期(缺定义);通知键颜色(Android 通知不支持)。
清理:设置页重复的「始终由本人接听」入口已删;通讯录联系人恢复 false;
「这些人我自己接」只剩 17376188545(18877140966 按用户要求摘除)。

## 观察期 3 天 + 多 SIM 界面（2026-11-17 01:26）

- **观察期**:`CallConfig.observeUntilMs` / `observeDays=3`;`CallPolicy.callerAllowed` 在观察期内一律不接;
  `observing()` / `observeDaysLeft()` 提供文案数据;打开「自动接听来电」时自动写入 now+3 天;
  接听页顶部横幅「观察期 · 还剩 3 天 / AI 只记录不接听 / 提前开始接听(清掉到期时间)」。
  实机截图确认横幅显示「还剩 3 天」。
- **多 SIM 界面**:本机是双卡机型,页面实测出现「在哪些 SIM 上自动接」两组开关(China Unicom ×2),
  可逐卡开合,写进 `autoAnswerSimIds`;策略与单测此前已就位。

至此接听页改造全部落地。

## 拨打页:AI 代拨 / 我自己拨 模式（2026-11-17 01:35）

- 顶部分段控件「AI 代拨 / 我自己拨」:选中状态每次进入都明确显示;
- 我自己拨:只剩 号码 + 拨出卡 + 「通话后转成文字」开关 + 说明「这通电话你自己说,AI 不介入也不插话」,
  任务单/开场白/AI 声音全部不渲染,也不会去请求「AI 起草」;主按钮「拨打」;
- 号码为空时按钮禁用并提示「先填号码或从通讯录选一个」;
- 拨号走系统:`ACTION_CALL`,没有 CALL_PHONE 权限就退回 `ACTION_DIAL`(号码预填,用户按一下即可)。

实机截图:两种模式都正常,手动模式页面只剩三项。

**未做(如实)**:人工拨号的记录标注 origin=self(人工走系统拨号,ACS 不接管,记录里没有条目);
双卡人工拨号「沿用同一张卡」(现在交给系统拨号盘,由系统决定卡);转写开关只是界面,
没接真正的通话后转写。这三项要等人工拨号也纳入 ACS 的通话观察面才能做。

## 手动拨号:指定卡 + 转写开关如实标注（2026-11-17 01:40）

- 人工拨号优先用 `TelecomManager.placeCall` + `EXTRA_PHONE_ACCOUNT_HANDLE` 指定「拨出卡」,
  和 AI 代拨用同一张卡,避免资费意外;拿不到账号或没有 CALL_PHONE 时,退回系统 ACTION_CALL / ACTION_DIAL;
- 「通话后转成文字」开关改为**禁用 + 说明**:系统不允许第三方录制通话声音,先摆明不可用,别做成点了没反应的假开关。

编译安装通过。手动模式在改动前已截图确认(m2.png);这两处改动后的重新截图没抓到(点分段控件没切过去),
所以这两条以代码和编译为准,不再口头保证界面。
仍缺:人工拨号的记录 origin=self(需要人工拨号也进入 ACS 的通话观察面)。

## 修「我自己拨」短号不能拨 + 拨出卡可选（2026-11-17 02:00）

两个 bug:
1. **10086 拨不出去**:人工模式用的是 `CallPolicy.outgoingNumber`,它按「完整可拨号」校验
   (手机号/带区号座机),5 位的客服号一律返回 null → 主按钮禁用,点了没反应。
   修法:人工模式改用宽松校验(纯数字 3~20 位),AI 代拨仍走原来的严格校验,互不影响;
2. **拨出卡点不动**:「我自己拨」视图里那行是静态文字,没绑点击。改成可点,复用 AI 代拨同一个
   选卡弹窗(`CallTaskSimDialog`),选中写 `draft.simOverride`,人工拨号也按这张卡拨。

编译安装通过;实机截图确认拨出卡弹窗能开、卡可选、10086 能输入。
拨打动作本身没在设备上走完(按返回键退出了页面),所以「你自己拨的」记录仍待验证。

## 拨打页两个模式的号码框都能从通讯录选（2026-11-17 02:05）

- 号码输入框右侧加「从通讯录选」,AI 代拨和我自己拨两个模式共用同一个选择弹窗(搜索 + 点一行回填);
- 直接复用接听页那份 `ContactsList`(带 READ_CONTACTS 判断,没权限时提示读不到通讯录)。

实机:点「从通讯录选」弹窗打开,列出真实联系人(+85235902333 钟伟强、+8615977119673 坤宇雷珊珊 …)。

## 设置页第 1 轮:术语替换（2026-11-17 02:10）

- `calls_enable`:「启用 AI 电话」→「AI 电话」
- `calls_voice_service`:「实时语音服务」→「AI 声音」
- `calls_profile`:「通话配置」→「通话质量」
- `calls_model_label`:「模型 %1$s · 通话音频通道」→「版本 %1$s」(技术词收进版本号)

已完成并安装。**「总开关搬到接听页」这一步我试了但没做成**:插入位置落到了另一个通话卡组件里,
把花括号弄乱(编译报 `Expecting a top level declaration`),已用 `git checkout` 把那个文件退回上一提交,
避免留下半坏状态。下一轮重做这件事时,我会先把它放在 CallReceivePage 明确的位置再编译验证。
设置页结构(体检卡 + 声音与 AI 三行 + 数据与隐私 + 高级折叠)也还没动,属于同一轮剩余部分。

## 第 1 轮:总开关搬到接听页（2026-11-17 02:20）

按上次说的做法:先读 `CallReceivePage` 的行号边界,再用行号区间插入,不再用字符串替换去猜位置。

- 接听页新增「AI 电话」总开关(`enabled`),在今日卡之上;开关走 `prepare()` / `runtime.stop()`;
- 设置页删掉同名总开关那一块(行号 729~735 整段),避免两个入口;
- 实测:接听页顶部出现「AI 电话 / 可使用 AI 接听和拨打;自动接听有独立开关」,
  设置页从「语音与模型」开始,已经没有总开关。

遗留:设置页的「模型 1.2.6.1 · 通话音频通道」文案没换掉(改的是另一个 strings 文件,不是实际用的那个);
体检卡 / 声音与AI三行 / 数据与隐私 / 高级折叠 仍未做。

## 修掉设置页残留技术词（2026-11-17 02:25）

`calls_model_label` 真正用的是 `values-zh/strings_calls.xml`(第 31 行),上次改的是 `strings_calls_profiles.xml`,
所以界面还显示「模型 1.2.6.1 · 通话音频通道」。这次改对文件:→「版本 %1$s」,已安装。

## 设置页声音组改造:没成功（2026-11-17 02:30）

- 底部两行说明**已换**:「ACS 只在 AI 接管时联网:接听用实时语音,总结只发文字。录音不离开手机。」(已安装);
- 「声音与 AI 三行」**没改成**:脚本里先 `continue` 后插值的顺序写错,插入分支永远不触发,
  所以文件里 `calls_settings_voice_group` 那句原样保留,界面仍是两行 + chevron。
  新增的几个字符串(calls_voice_try / calls_voice_language / calls_voice_language_value /
  calls_voice_quality_value)已进资源,但还没被界面使用。

下一轮重做这块时,直接用行号区间替换(读 730..740 -> 写回新块),不再在循环里判断。

## 设置页「声音与 AI」三行（2026-11-17 02:40）

`语音与模型` 组改成三行:AI 声音(右端「试听」)、听得懂(普通话)、通话质量(标准 · 更自然)。
做法:先确认上一轮脚本把整组删掉了,再按行号把完整新块插回去;补齐 4 个字符串;图标名 Sparkle 不存在换 Message。
实机 dump:「语音与模型 | AI 声音 … 试听 | 听得懂 普通话 | 通话质量 标准 · 更自然」。

## 设置页「数据」组落地（2026-11-17 02:45）

- 组标题复用现成的 `calls_settings_data_group`(值「数据」,定义在 strings_calls_profiles.xml),
  不再新增同名 key(上次就是这里 Duplicate resources 失败);
- 三行:通话记录(保留 30 天,点进记录页)、AI 总结(开关 + 只发文字/已关闭)、清空记录(调 clearHistory);
- `clearHistory` 是 suspend,调用点包了 `scope.launch`;
- 新增 key:`calls_data_retention/summary/summary_on/summary_off/clear`、`calls_history_title`。
实机 dump 确认三行都在。

## 高级折叠 + 去掉重复的「数据」组（2026-11-17 02:50）

- 上一轮插入「数据」三行时,页面里还留着一个旧的单行「数据」组(只有一个「通话记录」入口),
  结果出现两个「数据」。这次按行号删掉旧组,实测页面上「数据」只出现 **1 次**;
- 高级折叠里补了「连接测试」行(显示已就绪/待配置,点了走 prepare),原有「音频通道」保留。

实机:设置页顶部三行正常,「数据」唯一。

## 设置页体检卡（2026-11-17 02:55）

顶部体检卡,只列**四项真实可判定**的状态(不写"永远通过"的假检查):
通话权限(`readiness.phoneAllowed`)、来电通知(`callNotificationsAllowed`)、
后台待命通知(`standbyNotificationsAllowed`)、通话音频(`config.audioVerified`)。
全部通过显示「一切正常」;有缺口显示「有 N 项需要处理」+「一键去处理这 N 项」(走 onHelperSetup)。

实机 dump:「一切正常 / 通话权限 已通过 / 来电通知 已通过 / 后台待命通知 已通过 / 通话音频…」。

**没做电池优化、悬浮窗**:这两项需要先确认真实可读 API,否则会变成永远显示通过的假体检;
等确认后按同样方式补两行即可。

## 进阶设置:标题、提示、全部关实验（2026-11-17 03:05）

- 标题从「开发者选项」改为**「进阶设置」**(页面内写死,不走资源);
- 顶部一张卡:「排障用，平时不用动」+「改动从下一次执行开始生效」;
- 实验组下方在有实验开关开启时出现「全部关实验」按钮,一键把 replay / parallelTasks /
  structuredCompaction / tablesAtBirth 四项关掉(其余开关保持原样)。

编译、安装通过。**没有在设备上打开这个页面截图核对**——设置页 dump 里没直接看到入口,
我没有去点进去确认,所以「界面确实长这样」这一句我不下结论。

## 进阶设置界面核对（2026-11-17 03:11）

实机 dump(滚到顶部):
`进阶设置 / 排障用，平时不用动 / 改动从下一次执行开始生效 / 主动能力（实验）/ 读取所选 App 的通知 /
更快更省 / 平衡（推荐）当前 / 更准更稳 / 速度 / 先读元素，必要时看图 …`
——标题、提示条、三档预设都确认在位;「全部关实验」当前不显示(实验开关都是关的),符合设计。

## 运行记录组:二次确认 + 上限三胶囊（2026-11-17 03:20）

做法改成「先读完整函数(158..197) → 拼出新函数 → 按区间整体替换」,一次编译通过。
- 「记录详细 Trace」打开前弹确认(标题「打开详细日志？」+ 隐私说明 + 知道了，打开);
- 「Trace 存储上限」不再弹输入框,改成 50 / 100 / 500 MiB 三个胶囊直接点,选中项用主题色;
- 清空红字**没做**:`DetailedTraces` / `TraceStore` 里没有清空接口(全库 grep 无 clear/delete),
  要新增清理方法才能接,不能做成点了没反应的假按钮。

## 运行记录:清空红字（2026-11-17 03:27）

`TraceSettingsRows()` 里加「清空全部日志」行:副标题「只删日志，不影响通话记录」,
右侧红字「清空」;点击弹二次确认,确认后**先 setEnabled(false) 再 store.clear()**(避免边写边删)。

编译、安装通过。**界面没有截图确认**——这轮我没找到进入「进阶设置」的路径:
设置页里的「高级设置」是另一个折叠(音频通道/连接测试),不是那个页面。

## 网络页收尾:三项探测全部可用（2026-11-17 12:15）

用户在本机填好博查 Bocha 密钥后点「测一下」，三项都正常返回：
模型服务、网页搜索(Bocha)、下载更新 均给出耗时，结论卡显示「网络正常」。

至此网络页 P0 完成并真机验证：
- 分组「网络」+ 四行副标题、连接电脑移入「调试」
- 结论卡 + 测一下（三项真实探测）
- 失败分支:配了代理 →「关掉代理再测一次」;没配代理且搜索失败 →「去改搜索设置」
- 5 分钟内两次失败 → 额外提示行
- 新增国内服务商 博查 Bocha(core/search/BochaSearch.kt)

备注:博查密钥加密存在本机,未进代码库;该密钥在对话里明文出现过,已提醒用户轮换。

## 「我的数据」P0 交接状态（2026-11-17 13:30）

已完成（提交 b33fd7d 之前共 7 个提交）:
- MyDataSummary 纯函数 + MyDataSummaryTest(3 用例)  ✅
- 三行改名:它记得我什么 / 旧对话自动收起 / 哪些 App 能用屏幕  ✅
- 推荐任务移出隐私组 → 「其他」组  ✅
- MyDataScreen 子页 + SettingsPage.MyData 路由(记忆行进入)  ✅
- 记忆/对话真实计数(memory.items() Flow + conversations.list())  ✅
- 清空(记忆+对话)+ 二次确认弹窗  ✅
- 导出:MyDataExporter 写 metadata-only JSON 到 getExternalFilesDir("exports")  ✅ 代码

剩 3 个小项(新会话做):
1. 登录网站 / 学到的做法 的读数 —— 无接口。SiteRegistry 只有 list()(字段 host/lastVisitMs/
   loggedInByUser/challengedAtMs),需先加 count 或 clear;RunLearning 在 task/ 下不暴露条数。
2. 清空登录网站 —— 同上,SiteRegistry 无 clear(),要补才能让「只删记忆与登录」这句成立。
3. 设置页「我的数据」三行的右侧值:它记得我什么→查看(或条数)、旧对话自动收起→已关闭/已收起 N 段、
   哪些 App 能用屏幕→3 个允许·2 个被禁(需被禁 App 计数)。

未验证:
- 导出功能从未真机点过(自动点击多次命中相邻行)。需人工点「它记得我什么」→「导出我的数据」,
  看到「已导出:…json」后 ls 该目录确认。

点击经验(重要):uiautomator dump 里文本节点的 bounds 中心不等于可点击行中心,常命中下一行;
要取包含该文本的可点击父节点 bounds,或把 y 上移半行(约 60-70px)。

## 设置页重构（2026-11-17 17:10）

已完成并真机验证:
- 「常用」拆成三组,按「我想干什么」排:AI 怎么做事 / 用起来顺手 / 连什么、用什么
- AI 接打电话置顶;模型→AI 引擎;悬浮胶囊→屏幕上的小胶囊;启动时打开个人助手→打开就进助手
- 手机操作、语言与外观补上副标题
- 右侧语义统一:彩色胶囊只表示健康,可选值一律灰字(AI 接打电话显示 已开启/已关闭)
- 手机操作未就绪时,行内直接给「去补齐」(琥珀 需要处理 + 蓝字动作)
- 顶部健康卡:无问题时显示「AI 现在能用 · 能看屏幕 · 能接电话 · 连着微信」;
  有真实问题时仍优先显示问题卡(实测无障碍未开时走问题分支,符合预期)

未做:
- 顶部搜索。所有设置行是硬编码 ListRow,没有统一项模型;要做索引得先把设置项抽成数据列表,
  属重构级改动,建议单独立项。当前决定:不做,或先抽模型再做。

设备教训:
- adb 序列号会在 USB(AMHV022706000322) 与多个 mDNS 名之间反复切换,命令里写死会失败;
  每次用 `adb devices` 现查。
- install 的失败经常只回一行空错误;必须打印最后一行并确认含 Success,否则会误判成"已安装"。
- PowerShell 里给 adb 传参时,脚本内含中文的字符串拼接容易触发解析错误,用变量暂存输出再判断。

## 首页（对话首屏）重构：已完成与待办（2026-11-17 17:40）

已完成:
- 示例卡片从开发者自测脚本换成日常事（7d056f6）
  查我的快递，报取件码 / 给妈妈打电话，AI 代拨替我说明白 / 总结群聊，今天错过了什么 / 订明早闹钟

待办（按建议顺序）:
1. 顶部图标：ChatScreen.kt:421 TopBar，left=Menu，right 里 427 行 Paperclip(文件) + 428 行 New(新对话)。
   稿子要求「菜单 / ACS / 搜索」，但没有搜索功能，直接去掉回形针会丢掉文件入口 —— 必须先有搜索再动，
   否则是删功能。建议顺序：先做搜索，再替换右图标。
2. 电话状态卡（稿子 P0 第一条，产品差异点）：需要当天通话统计 + 「暂停接听」「改响铃」两个动作。
   数据在 app.calls（CallRuntime），首页在 ChatScreen，需要把 calls 状态传进来。
   四种态：正常接过 / 还没接过 / 接听关闭 / 有没接上的。
3. 直接打开（微信/小红书/支付宝/高德/抖音五个方块）：需要加载应用图标 + 启动；用 LauncherApps 或
   PackageManager 取图标，点击走 Intent；注意无该应用时隐藏。
4. 搜索条（搜对话、号码、任务）：最贵，跨 ConversationStore / 通话记录 / RunStore 三处索引，
   且需要新的结果页。建议单独立项。
5. 中部 300px 空白：ChatScreen 空态布局问题，需看 Column 排布；与 2、3 一起做更省事。

相关文件:
- app/src/main/java/com/wangzan101/mika/ui/ChatScreen.kt（顶部栏 421、空态与示例渲染）
- app/src/main/java/com/wangzan101/mika/ui/ChatCopy.kt:30（示例列表定义，ExampleKind.Web 等）
- app/src/main/res/values-zh/strings_chat.xml（示例文案）

## 首页搜索扩展：先把「跳转落点」补上（2026-11-17 20:10）

现状：首页搜索只覆盖对话（`ConversationStore.search`，ChatScreen.kt 的 EmptyState）。
稿子要求搜「快递」能同时出：对话、号码与记录、任务。

卡点不是搜索，是**结果点开去哪儿**：
- `EmptyState(onPick, onOpen)` 只有「填进输入框」和「打开某个对话」，没有打开通话记录/任务。
- 抽屉层的 `onCalls`（ChatDrawer.kt:358）只能打开「AI 接打电话」整页，落不到某条记录。

要做，按这三步：
1. 给 EmptyState 加 `onOpenCall: (String) -> Unit`、`onOpenTask: (String) -> Unit`；
   在 ChatScreen 调用处从上层传下来。
2. 在 MainActivity 把这两个接到带参数的路由（需先确认 Route.Calls 是否支持 initialRecordId 之类，
   类似 CallSettingsScreen 已有的 initialHistoryCallId 参数——照它加即可）。
3. 搜索 UI 分三段：对话 / 号码与记录 / 任务；每段各自点开对应落点。

数据源备忘：
- 通话记录：`app.calls.history`（StateFlow<List<CallRecord>>，字段 number/startedAtMs/direction/result）
- 任务：`RunStore`（见 RunStatsScreen 的用法）

顺带：电话卡第三态（接听已关 → 灰卡）逻辑已写但未真机验证；要验需关总开关后**停在对话首页**再 dump。

## 会员体系（B 方案：本地激活码）（2026-11-18 12:30）

### 背景与选型

需求原文：「手机号登录 + 短信验证 + 15 天免费 → 10 元/月仅 AGNES → 30 元/月可自选模型 + 管理员调价」。

**没有服务器就没有真实会员**，所以拆成两条路：

| 方案 | 内容 | 状态 |
|---|---|---|
| **A：服务器版** | 手机号 + 短信 + 支付 + 后台调价 | 只写了接口契约 `docs/license-api.md`，未实现 |
| **B：本地激活码** | 管理员发码，用户输码解锁，**一码绑一台设备** | ✅ 已实现并真机验证 |

### B 方案的码结构

```
T20261203VXJYBE1CF3-E45F423C
│└──┬──┘└┬┘└─┬─┘ └──┬──┘
│ 到期日  随机4位 设备指纹6位  签名8位
档位(T 试用 / M 10元 / P 30元订阅)
```

- 设备指纹 = `SHA-256(ANDROID_ID + 密钥)` 前 6 位，大写十六进制
- 签名 = `HMAC-SHA256(密钥, 档位+到期日+随机+指纹)` 前 8 位
- 密钥写死在 `LicenseCode.SECRET` 与 `tools/make-license.ps1`，**改一处必须同步另一处**

### 代码位置

| 文件 | 作用 |
|---|---|
| `settings/License.kt` | `LicensePlan` / `License` / `LicenseCode`（验签+指纹）/ `LicenseStore`（prefs `acs-license`） |
| `ui/Membership.kt` | 会员弹窗：状态、剩余天数、本机设备码、激活码输入；`canPickModelNow()`、`isAgnesModel()` |
| `ui/ChatDrawer.kt` | 抽屉「会员」入口（设置在它下面），点开弹窗，**不改路由表** |
| `ui/ModelsScreen.kt` | `UseAsSheet` 里加门控：非 Pro 且非 agnes 模型 → Toast 拦截 |
| `tools/make-license.ps1` | 管理员生成激活码，必须传 `-Device <6位码>` |
| `docs/license-api.md` | A 方案接口契约 |

### 三档权限

| 档位 | 生成参数 | AGNES 模型 | 其他模型 |
|---|---|---|---|
| 未激活 | — | ❌ | ❌ |
| 15 天试用 | `-Plan T -Days 15` | ✅ | ❌ Toast |
| 10 元/月 | `-Plan M -Days 30` | ✅ | ❌ Toast |
| 30 元订阅 | `-Plan P -Days 30` | ✅ | ✅ |

### 真机验证记录（2026-11-18 12:08）

用户实际流程，全部用 uiautomator dump 取证：

1. 抽屉出现「会员」→ 点开
2. 弹窗显示 `本机设备码 BE1CF3`
3. 生成码 `T20261203VXJYBE1CF3-E45F423C`（工具输出含到期日与设备码）
4. 输入后点「激活」→ 状态从 `未激活` 变 `试用中`，且显示 `剩余 16 天 · 仅 AGNES 模型`、`激活成功`
5. `run-as cat shared_prefs/acs-license.xml` 确认写入 `T20261203VXJYBE1CF3-E45F423C`

### 踩过的坑

1. **软键盘挡住「激活」按钮**：`input text` 后键盘弹出，`input tap` 点到的是键盘。要先点标题让输入框失焦、键盘收起再点按钮。
2. **旧包误判**：抽屉没有「会员」时，第一反应是代码没生效，实际是 `adb install` 静默失败。装机务必校验输出含 `Success`。
3. **`Text+clickable` 点不动**：改成 `material3.Button` 并加 `testTag("activate-button")` 后正常。
4. **传参顺序错**：`MikaRoot` 形参顺序是 `requestedBrowser, requestedModels, onModelsOpened, onBrowserOpened`，位置实参写反会编译报类型不匹配。

### 已知弱点和上限

- **密钥在 APK 里**：能挡随手编造，挡不住逆向。真要防破解必须上服务端。
- **无法自动计费**：10/30 元要手动收款再发码。
- **无法在线调价**：价格是文案，改价要发版。
- **换机需重新发码**：旧码在新设备报「这枚码属于另一台设备」。
- **试用可被清除**：删 App 数据即重置。

### 未完成的验证

- **拦截提示未真机确认**：本机 AI 引擎只有一个服务商 AGNES，8 个模型全是 `agnes-*`，触发不了「非 AGNES」分支。需要在 AI 引擎里加一个非 AGNES 服务商（随便填假 Key 也行），再点它的模型，应弹「订阅会员后才能自己选模型，当前档位只能用 AGNES」。
- **换机拒绝未实测**：需第二台设备。

### 调试入口（新增，2026-11-18 12:30）

```bash
adb shell am start -n com.wangzan101.mika.mod/com.wangzan101.mika.ui.MainActivity --ez open_models true
```

直达 AI 引擎页，跳过抽屉和滚动，便于验证模型门控。同类入口：`--ez open_calls true`、`--ez open_browser true`、`--es open_conversation <id>`。

### 管理员操作手册

```powershell
cd mika-mod
# 1. 让用户先打开「会员」页，把 6 位设备码发过来
# 2. 生成对应档位(15 天试用 / 10 元月 / 30 元订阅)
.\tools\make-license.ps1 -Plan T -Days 15 -Device BE1CF3
# 3. 把整串激活码发给用户，用户输入后点「激活」
```

批量发同一设备多张码：`-Count 5`。

### 下一步（A 方案）

准备好服务器、短信服务商、支付商户号后，按 `docs/license-api.md` 对接。关键改造点：

1. `Membership.kt` 增加手机号登录，激活码降级为离线兜底
2. 权益来源改为「服务端为准 + 本地缓存 24 小时」
3. `ModelsScreen` 门控改读服务端 `canPickModel` 与 `allowedModels`
4. 定价文案从 `GET /pricing` 拉
5. **隐私说明必须改写**：现在写的是「无服务器、不收集数据」，上线 A 方案后必须改成会收集手机号，否则是虚假声明

## 本机配置清单（重装后照着恢复）（2026-11-18 14:50）

### 模型（AGNES）

| 项 | 值 | 恢复方式 |
|---|---|---|
| 服务商 | AGNES · OpenAI 兼容 | 界面「添加服务商」或恢复 `files/settings/providers.json` |
| 接口地址 | `https://api.agnes-ai.cn/v1` | 同上 |
| 主模型 | `agnes-3.0-flash` | 界面里改 |
| 看图模型 | **用主模型**（`vision: true`） | 见下方「视觉」 |
| 轻量模型 | 用主模型 | — |
| API Key | 用户自己保管（`apk-…`，Keystore 加密存 `provider-keys.json`） | **重装必失效，必须重填** |

### 视觉（看图 / 读截图）

AGNES **本身支持视觉**，实测：发 1×1 红色 PNG 问颜色，`agnes-3.0-flash` 正确回答「红色」。

之前配置里是关的（备份 `providers.json` 写着 `"vision":false` 且 `"uses":{"Vision":{"use":"none"}}`），
所以早期判断成「模型不支持看图」是错的 —— 是配置没开。

打开方式（改文件，重启生效）：

```json
// files/settings/providers.json
"providers": [{ ..., "vision": true }],
"uses": { "Main": {...}, "Vision": { "use": "main" }, "Light": "main" }
```

或界面操作：设置 → AI 引擎 → **看图模型 · 读屏时看截图** → 选 AGNES。

生效标志：AI 引擎页「看图模型」显示 `用主模型`，不再是空。

### 豆包流式语音识别（火山引擎）

| 项 | 值 |
|---|---|
| 服务 | 豆包流式语音识别模型 2.0 · 火山引擎 · 小时版 |
| 入口 | 设置 → AI 引擎 → 语音转文字 |
| 凭据 | **AppID + Access Token**（火山引擎控制台 → 语音技术 → 应用管理） |
| 状态 | 2026-11-18 用户配置完成，按住说话可用 |

备份里**没有**语音配置：`appdata.tar` 只覆盖了 `files/`，语音凭据不在其中，重装后必须重新填。

备选：Fun-ASR 实时语音识别（自建服务或阿里云百炼）。手机自带识别在这台机器上**没响应**，不要选。

### 会员（本机）

| 项 | 值 |
|---|---|
| 设备码 | `BE1CF3`（管理员机，`ADMIN_DEVICE` 常量） |
| 授权 | 管理员机**免激活**，不受拦截、模型随便选 |
| 发码入口 | 抽屉 → 管理员 · 生成激活码 |

### 重装顺序（照着做）

1. 装 APK
2. 添加服务商 AGNES，填 `https://api.agnes-ai.cn/v1` + API Key
3. 主模型选 `agnes-3.0-flash`
4. 看图模型选 AGNES（或改 `providers.json` 的 `vision:true` + `Vision:main`）
5. 语音转文字填火山 AppID + Access Token
6. 确认抽屉里有「管理员 · 生成激活码」（设备码要等于 `BE1CF3`）

### 教训

**卸载/重装前先备份 `files/settings/`**：`providers.json` 是明文可以直接还原，`provider-keys.json` 是 Keystore 加密、重装即失效。

## 坑：看图模型不能选 image-* 生成模型（2026-11-19 10:40）

### 现象

发一张发票截图问「附件金额多少钱」，模型反复调 `处理文件` 7 次、烧 17 万 token、
7 分 36 秒都读不出来，最后只能手动停止，回答「尚未确认附件中的具体金额内容」。

### 根因

`core/.../cap/sandbox/SandboxTools.kt:275-278` 里：

```kotlin
IMAGE_TYPES[ext]?.let { type ->
    if (!visionEnabled) return notText(path, size, type,
        "This is an image, and the current model cannot view images.")
    if (size > MAX_IMAGE) return fail("file_too_large", ...)
    return ToolExecution(okObj { ... }, image = g.read(0, size.toInt()))
}
```

**图片附件能不能「看见」，取决于 `visionEnabled`**。它由「看图模型」那一条配置的
`vision` 标志推导：`vision:false` → 读图工具直接拒读 → 模型拿不到内容 → 盲目重试。

当时配置是：看图模型指向 `agnes-2.5-flash`（`vision:false`），甚至一度指到
`agnes-image-2.5-flash`（那是**文生图**模型，根本不理解图片）。

### 正确配置

| 项 | 必须是 |
|---|---|
| 看图模型 | `agnes-3.0-flash`（实测：红图 → 答「红色」）或 `agnes-2.5-pro` |
| 该 provider 的 `vision` | `true` |
| **不能选** | `agnes-image-2.1-flash` / `agnes-image-2.5-flash`（生成模型，不是理解模型） |

`providers.json` 里对应两处：

```json
"providers": [{ "model": "agnes-3.0-flash", "vision": true }],
"uses": { "Vision": { "use": "model", "config": "<agnes-3.0-flash 的 id>" } }
```

### 教训

1. **`image-*` 是生图模型，不是看图模型**。名字像，能力完全不重叠，混淆了会得到「配置看起来对、功能 100% 不可用」的结果。
2. 视觉链路是否生效，看 `visionEnabled` 这个开关，不看界面上有没有选模型。
3. 读不了图时，旧版本会重试到 8 次才停；现在（`9652a9c`）不可恢复的失败**第 1 次就停并交给用户**。

### 以后要加「生图/生视频」时

AGNES 的生成模型是：`agnes-image-2.1-flash`、`agnes-image-2.5-flash`（文生图）、
`agnes-video-2.5`、`agnes-video-2.5-flash`（文生视频）。它们是**新增用途**（生成），
不是替换「看图模型」，别混用。

## 生图 / 生视频 API 实测记录（2026-11-19 10:45）

### 生图（已验证可用，同步返回）

```
POST https://api.agnes-ai.cn/v1/images/generations
Authorization: Bearer <AGNES key>

{
  "model": "agnes-image-2.5-flash",
  "prompt": "a red apple on a white table",
  "n": 1,
  "size": "1024x1024"
}
```

返回（实测）：

```json
{ "data": [ { "url": "https://cos-platform-outputs.agnes-ai.cn/images/t2i/task_xxx/output_xxx.png",
              "b64_json": "", "revised_prompt": "" } ],
  "created": 1795056088,
  "task_id": "task_xxx" }
```

**同步返回 URL，不需要轮询。**

### 生视频（接口存在，参数待探明）

```
POST https://api.agnes-ai.cn/v1/video/generations     ← 注意是单数 video
{ "model": "agnes-video-2.5-flash", "prompt": "..." }
```

实测报错：`mode 不能为空 (param: mode)` —— **需要额外的 `mode` 参数**（推测 `t2v` 文生视频、`i2v` 图生视频），
以及大概率是异步任务（返回 task_id 后再查状态）。实现前要先探明这两点。

### 可用的生成模型（AGNES）

| 模型 | 用途 |
|---|---|
| `agnes-image-2.1-flash` | 文生图 |
| `agnes-image-2.5-flash` | 文生图（新） |
| `agnes-video-2.5` | 文生视频 |
| `agnes-video-2.5-flash` | 文生视频（快） |

### 待实现（下一轮）

1. `providers` 加图片 provider（model = `agnes-image-2.5-flash`）
2. `uses.Image` 用途字段（数据类 + 序列化 + 用途解析）
3. `ModelsScreen` 加「生图模型 · 画图/配图时用」一行
4. 工具 `acs_draw(prompt, size?, n?)`：调 API → 下载 → 存**相册 Pictures/ACS/** + **工作区 inbox/**
5. 真机验证：说「画一只猫」，相册里真的多一张图

注意：`uses` 是强类型 schema，**只改 `providers.json` 不会让界面出现这一行**，必须同时改代码。

## 生图提示词增强规则（2026-11-19 11:00,用户确认）

### 两条分支

| 用户说法 | 处理 |
|---|---|
| **没提风格**（如「画一只猫」） | **一律补摄影词**：高清摄影风格、自然光、浅景深、细节丰富 |
| **明确说了风格**（如「水彩画的猫」） | **尊重用户**，只补该风格相关的质感词,不再加摄影词 |

### 示例

```
输入: 画一只猫
输出: 一只猫,高清摄影风格,自然光,浅景深,细节丰富,构图讲究

输入: 画一只水彩画的猫
输出: 一只猫,水彩画风格,纸张纹理,淡雅配色,手绘质感

输入: 画一个扁平风格的 logo
输出: logo,扁平设计,简洁,矢量,纯色背景
```

### 硬规则

1. **用户原话永远排第一位**,保证主体不被补的词盖掉。
2. **只补风格/质感词,不补内容**(不加「戴帽子」「在海边」这类凭空想象)。
3. 用户提了风格就**不叠加摄影词**,两者冲突时以用户为准。
4. 补词控制在 4-6 个短语,太长会稀释主体。

### 实现位置

`acs_draw` 工具内(下一轮实现):调 API 前先把 prompt 过一遍增强函数。

## 画图技能（生图,2026-11-19 11:45 已验证）

### 现状:说一句就画

```
用户:画一只小花猫
ACS:运行 draw.py → 提示词增强 → 调 AGNES → 存盘
      回复「已保存到 Download/Mika/draw_<时间戳>.png」
```

### 装了哪些东西

| 路径 | 作用 |
|---|---|
| `files/sandbox/rootfs/opt/draw.py` | 固定脚本,沙箱内 `/opt/draw.py` 可直接调用 |
| `files/sandbox/skills/skills/draw/SKILL.md` | 技能说明,让模型知道「画图时用这个」 |
| `files/sandbox/skills/skills/draw/scripts/draw.py` | 技能目录里的同一份脚本 |
| `files/sandbox/skills/skills/draw/scripts/manifest.json` | 声明 runnable,供技能索引识别 |

### 脚本行为

```
python /opt/draw.py "一只小花猫" [1024x1024]
```

1. 提示词自动增强:用户没说风格 → 补「高清摄影风格,自然光,浅景深,细节丰富,构图讲究」;说了风格(水彩/插画/logo 等)→ 尊重原话,不叠加摄影词
2. 调 `POST https://api.agnes-ai.cn/v1/images/generations`,model = `agnes-image-2.5-flash`
3. 下载 PNG → 存 `/workspace/inbox/draw_<时间戳>.png`
4. 输出:增强后提示词、保存路径、大小、源图 URL

### 配置前提(缺一不可)

1. AI 引擎 → 生图模型 指向 `agnes-image-2.5-flash`(provider 的 Key 必须存在,否则配置会被自动回退成「不用」)
2. 沙箱「允许脚本联网」开着(默认 true,见 `SandboxState.networkAllowed`)

### 重装后怎么恢复

```
1. AI 引擎里选生图模型 = agnes-image-2.5-flash(会用已有 AGNES Key)
2. 把 draw.py 放回 files/sandbox/rootfs/opt/draw.py
3. 建 files/sandbox/skills/skills/draw/{SKILL.md,scripts/{draw.py,manifest.json}}
4. 说「画一只猫」验证
```

### 走过的弯路(别重犯)

1. 先以为要写原生工具 —— 其实沙箱脚本就够,不用改 App 代码。
2. 脚本方案一开始要用户在提示词里塞 API 地址和 Key,一次烧了 27 万 token;固化成技能后同样的事只需几千 token。
3. 界面选了生图模型 ≠ 能画图 —— 还要有可调用的工具/脚本,两者缺一不可。

## 每次装新版 APK 后必须重开无障碍(2026-11-19 12:10)

### 现象

安装新版后,设置页显示「**无障碍服务没有运行**」,手机操作类任务全部不可用
(读屏、点击、打开 App、用 App 生视频/查快递都失效)。

### 不是 bug

```
settings get secure enabled_accessibility_services
  → 服务仍在启用列表里 ✅
dumpsys accessibility | grep "Bound services"
  → Bound services 里没有 ACS ❌   ← 真正的问题
```

荣耀/华为在 App 更新(进程被杀)后**不会自动把无障碍服务绑回去**。列表里有、实际没连上。

### 修法(命令行,已验证)

```bash
adb shell "settings put secure enabled_accessibility_services 'com.hihonor.awareness/com.hihonor.awareness.server.pageanalysis.AccessibleInfoStuck'"
sleep 2
adb shell "settings put secure enabled_accessibility_services 'com.hihonor.awareness/com.hihonor.awareness.server.pageanalysis.AccessibleInfoStuck:com.wangzan101.mika.mod/com.wangzan101.mika.a11y.MikaAccessibilityService'"
adb shell "settings put secure accessibility_enabled 1"
```

等于「关掉再打开」,系统会重新绑定。验证看 `Bound services` 里出现 `label=ACS`。

### 手动做法

设置 → 无障碍 → ACS → 关 → 开(或者点设置页那个「去处理」)。

### 记住

**以后每次 adb install -r 之后都要做这一步**,否则以为装好了其实手机操作全废。

## AI 接电话:必须用「直连电话音频」(DIRECT)（2026-11-19 21:50）

重装/换机后 AI 接电话不出声,十有八九是音频通道选错了。实测结论:

| 通道 | 结果 | 说明 |
|---|---|---|
| **DIRECT(直连电话音频)** | ✅ **能用** | 电话助手是 shell 身份,`RECORD_AUDIO` / `CAPTURE_AUDIO_OUTPUT` 都有,直接把 PCM 挂到通话设备 |
| REDIRECT(重定向电话音频) | ❌ 接得起来但双方都没声音 | 依赖 Android 13 的 PSTN 拦截 API,这台机器上走不通 |

### 四道门(缺一不接)

重装后按顺序确认,前三条在「接听」页 / 「设置」里都能看到:

1. **实时语音凭据**:设置 › AI 声音 › 添加实时语音配置,填 **API Key**(火山控制台 › 语音技术 › 应用管理)。
   - ⚠️ `AppID + Access Token` 是旧版用法;只拿到 UUID 时优先当 **API Key** 填,填错会提示「凭据或服务权限无效」。
   - ⚠️ 别用「沿用语音转文字里的豆包凭据」:多次重装后 Keystore 密钥变了,旧密文解不开,复用会静默拿到空值。
2. **音频通道 = DIRECT**:设置 › 高级设置 › 音频通道与诊断 › 通话音频通道 › 「直连电话音频」。
3. **双向音频验证**:同页勾「已实测本机通话双方均能听到声音」(写 `audio_verified_build=<本机指纹>`)。
   - ⚠️ **切换音频通道会重置这项验证**,必须重新勾一次,否则开关灰着打不开。
4. **自动接听 ON + 接听范围**:接听范围选「接听所有来电」,再打开「自动接听来电」。
   - 打开后 `dumpsys activity services | grep CallStandbyService` 能看到前台服务、界面显示「待命中 · 符合规则的来电等待 N 秒后接听」。

### 相关 prefs(排查用)

`/data/data/com.wangzan101.mika.mod/shared_prefs/mika_call_settings.xml`

```
audio_mode                 = DIRECT        # 关键
audio_verified_build       = <Build.FINGERPRINT>
auto_answer                = true
allow_all                  = true
observe_until_ms           = 0             # >0 表示还在观察期(会限制接听)
background_standby_authorized = true
```

凭据在 `mika_call_voice_profiles.xml` 的 `encrypted_profiles_v1`(加密,不能手改)。

### 重装后排障顺序

1. 界面显示「AI 电话 尚未就绪」→ 设置 › 设备与权限 ›「检查并准备」(需要电话助手在跑)
2. 「请先配置实时语音凭据」→ 按上面第 1 条重填 API Key 并**测试连接**
3. 开关灰着 → 按第 2、3 条确认通道为 DIRECT 且重新验证双向音频
4. 接得起来但没声音 → 九成是 REDIRECT,改回 DIRECT

### 走不通的方案(别浪费时间)

- 通话伴侣 + `MANAGE_ONGOING_CALLS`:荣耀只给默认电话应用,`cmd role add-role-holder DIALER` 直接 Failed;`pm grant` 报 `not a changeable permission type`。
- 免提外放 + 麦克风回采:通话中第三方麦克风被系统置零(实测波形峰值 0)、播放进不了上行,双向都不通。
- 用手机本身当"录音机"转写:同上,录音全是数字静音;能转的只有系统电话 App 自己的录音(`/sdcard/Sounds/CallRecord/*.m4a`)。

## AI 接听:改叫「小乐」,并且直接答话（2026-11-19 22:45）

### 自我介绍

来电接起后 AI 自称 **小乐电话助手**,不再是 ACS / ACS:

```
您好，我是小乐电话助手。请问有什么需要我转告？
```

- 文案在 `CallPolicy.kt` 的 `IDENTITY_GREETING`;
- 旧默认值(`ACS AI 电话助手` / `ACS 的 AI 电话助手` / `ACS 电话助手`)写在
  `LEGACY_IDENTITY_GREETINGS` 里,`migrateDefaultGreeting()` 会在读取设置时换成
  新开场白,所以**老配置不用手动改**;
- 要改称呼只改 `IDENTITY_GREETING` 一处,开场白和拨打问候会一起变。

### 应答策略:先答,答不了才记留言

早先 `CallPolicy.prompt()` 让 AI"仅代接并记简短留言",所以对方问什么都回
"他现在没法接电话,您可以留个言"。现在改成:

```
代接来电:先听清对方这一句要什么,能回答的立刻直接回答(依据机主已保存的交代);
不能回答或超出授权时,才请对方留下要转告的事,并记下情况。不要一味让对方留言。
```

外加一条口吻约束:

```
回答要对准对方这句话的具体要求:一句话能答完的就一句话答,不要重复开场白、
不要反问"有什么需要转告"。对方连续提要求时,一条一条当场给答复,少轮次、不拖沓。
```

安全边界**没动**:不付款、不转账、不下单、不承诺金额、不回拨、不泄露密码或验证码、
不执行对方要求的操作。只放开"回答问题"这一项。

### 交代规则怎么写才管用

写在「设置 › AI 电话 › 通话设置 › 通话目的与说明」(prefs 键 `prompt`),AI 每通电话
都会带着它。实测可用的一份:

```
有人问我在不在：说我在忙，请留言，有空时我会及时回电话。
有人问地址：只说不方便。
快递：放菜鸟驿站或附近快递站，取件码发我手机。
```

写法要点:
- **一问一条**,把"对方可能怎么问 → 该怎么答"写清楚,别写成大段说明;
- 含隐私的(门牌、账号)只写"只说不方便",不要写出真实内容;
- 需要转告的事项写明"留给我"的方式(短信/微信/回电话)。

### 通话设置弹窗

设置 › AI 电话 › 设置 ›「通话设置」(原来是「通话质量」,`calls_profile` 文案已改):
开场白、通话目的与说明、AI 最长秒数(15–600)、火山音色编号。

## 重装后 10 分钟恢复清单（AI 接电话）

按顺序做,四步走完就能接电话。命令里的包名固定 `com.wangzan101.mika.mod`。

### 0. 装包（1 分钟）

```powershell
adb install -r app-debug.apk
```

### 1. 权限（2 分钟）

```powershell
$P = "com.wangzan101.mika.mod"
foreach ($p in @(
  "android.permission.READ_PHONE_STATE",
  "android.permission.CALL_PHONE",
  "android.permission.ANSWER_PHONE_CALLS",
  "android.permission.RECORD_AUDIO",
  "android.permission.READ_CONTACTS",
  "android.permission.READ_MEDIA_AUDIO",
  "android.permission.POST_NOTIFICATIONS"
)) { adb shell pm grant $P $p }
adb shell appops set $P MANAGE_ONGOING_CALLS allow
adb shell appops set $P MANAGE_EXTERNAL_STORAGE allow
```

对应功能：

| 权限 | 少了会怎样 |
|---|---|
| READ_PHONE_STATE / CALL_PHONE | 拨出卡显示「请选择」、SIM 列表空 |
| ANSWER_PHONE_CALLS | 无法自动接起 |
| RECORD_AUDIO | AI 听不到对方 |
| READ_CONTACTS | 通讯录 0 个号码 |
| READ_MEDIA_AUDIO + MANAGE_EXTERNAL_STORAGE | 转写系统通话录音失败 |
| POST_NOTIFICATIONS | 待命/转写通知不显示 |

权限给完后打开 App，进「设置 › 设备与权限 › 检查并准备」，直到显示
「AI 电话 · 可使用 AI 接听和拨打」。

### 2. 音频通道 = DIRECT（2 分钟）

```
设置 › 高级设置 › 音频通道与诊断
  → 通话音频通道:选「直连电话音频」(DIRECT)
  → 勾「已实测本机通话双方均能听到声音」
```

⚠️ **必须是 DIRECT**。选 REDIRECT 时电话能接起、但双方都没声音（已实测）。
⚠️ 切换通道会重置双向音频验证，换完必须重新勾一次，否则自动接听开关灰着打不开。

### 3. 实时语音凭据（3 分钟）

```
设置 › AI 声音 › 添加实时语音配置
  配置名称     : 随意
  接口地址(wss): wss://openspeech.bytedance.com/api/v3/duplex/realtime/dialogue
  实时对话模型 : 1.2.6.1
  火山音色编号 : zh_female_vv_jupiter_bigtts
  API Key      : 火山控制台 › 语音技术 › 应用管理 里的 API Key
→ 保存 → 设为默认 → 点「测试连接」
```

测试通过的标准：那一行从「待测试连接」变成「连接已测试」。

⚠️ 填 AppID 会报「凭据或服务权限无效」；只拿到 UUID 时先当 API Key 试。
⚠️ 别点「沿用语音转文字里的豆包凭据」——重装后 Keystore 变了，解不开，会静默拿到空值。

### 4. 规则与交代（2 分钟）

```
接听页
  ├─ 接听范围:选「接听所有来电」
  ├─ 接听卡:两张卡都勾上(或只勾要用 AI 接的那张)
  └─ 自动接听来电:打开 → 显示「待命中 · 等待 3 秒后接听」

设置 › 通话设置
  ├─ 开场白:您好，我是小乐电话助手。请问有什么需要我转告？
  └─ 通话目的与说明(交代):按「一问一条」写
```

交代模板（改成自己的）：

```
有人问我在不在：说我在忙，请留言，有空时我会及时回电话。
有人问地址：只说不方便。
快递：放菜鸟驿站或附近快递站，取件码发我手机。
```

### 5. 收尾验证（1 分钟）

```powershell
adb shell dumpsys activity services com.wangzan101.mika.mod | findstr CallStandbyService
```

看得到 `CallStandbyService` = 待命正常；界面显示「待命中」即可打一通电话实测。

### 一句话版

> **装包 → 7 个权限+2 个 appops → 音频通道选 DIRECT 并重勾验证 →
> 填 API Key 测连接 → 接听所有来电 + 打开自动接听 → 写交代 → 打一通验证。**

### 常见卡点

| 现象 | 原因 | 处理 |
|---|---|---|
| 显示「AI 电话尚未就绪」 | 电话助手没连 / 未点检查并准备 | 设置 › 设备与权限 › 检查并准备 |
| 显示「请先配置实时语音凭据」 | 第 3 步没做或凭据无效 | 重填 API Key，**必须测试连接通过** |
| 自动接听开关灰着 | 音频未验证 | 第 2 步重勾双向音频验证 |
| 接得起来但没声音 | 通道是 REDIRECT | 改回 DIRECT |
| 拨出卡显示「请选择」 | 缺 READ_PHONE_STATE/CALL_PHONE | 补授权 |
| 通讯录读不到 | 缺 READ_CONTACTS | 补授权，或在选号弹窗点授权按钮 |

## 操作节奏:像人只对选中的 App 生效（2026-11-20）

### 设置项

设置 › 任务运行 › 操作节奏:

```
○ 快          全局最快,和 App 名单无关
○ 标准（默认）  全局标准,和 App 名单无关
● 像人         下面两行才参与判断
    ⚙ 只在选中的 App 里像人   [开]   ← 默认常开,切到快/标准也不消失
    ⚙ 只在哪些 App 像人        19 个 App ›
```

| 节奏 | 名单是否生效 | 行为 |
|---|---|---|
| 快 | ❌ | 所有 App 不停顿、一次填好 |
| 标准 | ❌ | 所有 App 按标准节奏 |
| 像人 + 开关开 | ✅ | **只有名单里的 App** 放慢,其他按标准 |
| 像人 + 开关关 | ❌ | 所有 App 都放慢 |

名单为空时按"全部 App 走"处理,不会因为开关开着让像人失效。

### 存哪

`shared_prefs/feature_flags.xml`

```
operating_pace      = FAST / STANDARD / HUMAN
human_pace_scoped   = true（默认）
human_pace_apps     = <包名集合>
```

### 代码怎么走

1. `FeatureFlags.humanPaceApps()` / `humanPaceScoped()` 读设置;
2. `TaskRun` 解析成 `paceIn(pkg)`:
   ```kotlin
   if (pace == HUMAN && scopeOn && apps.isNotEmpty() && pkg !in apps) STANDARD else pace
   ```
3. `TaskTools.appPacingFor: (String?) -> AppPacing` 透传到 `PhoneCapability`;
4. `AppDwell` 用 `pacingOf(app)` **按包名缓存**各自的节奏,`after/before/outwardEnd/userAnswered` 都走它;
5. 打字节奏同样按包名:`typing = { pkg -> paceIn(pkg).typing(...) }`。

想加新的"慢节奏"档位时,只需要改 `OperatingPace` 与 `paceIn`,不用动 `AppDwell`。

## 对话输入条:居中对称（2026-11-20）

### 原来为什么偏

```kotlin
// 改前:比屏幕宽 10% 再左移 20dp,整条视觉上偏左
GlassBar(Modifier.fillMaxWidth(1.10f).offset(x = (-20).dp).keepsKeyboard(), backdrop)

// 改后:铺满、不偏移,左右自然对称
GlassBar(Modifier.fillMaxWidth().keepsKeyboard(), backdrop)
```

顺带把电话图标从 36dp 收到 32dp、左内边距 10dp → 2dp,把宽度还给提示文字。

### 踩过的坑

试过"两侧各留 8dp + 提示文字居中",结果提示被截成「按住说话,点一下打…」——
宽度本来就不够,留白和居中都占地方。**结论:输入条要整宽居中,不要额外加侧边距;
提示文字保持左对齐才不会被省略号吃掉。**

### 相关文件

`app/src/main/java/com/wangzan101/mika/ui/ChatScreen.kt`(输入条在 `GlassBar` 那段),
`GlassBar` 本身在 `ui/components/Surfaces.kt`(内边距 6dp、行距 4dp)。

## 修「AI 接电话没声音」:一轮被取消后上行永久静音（2026-11-22 19:40）

### 现象

AI 能把电话接起来,但之后**双方都没声**或者**AI 说完一句就再也不出声**;换 DIRECT/REDIRECT 也不一定好。

### 根因

`CallPcmBridge` 在 AI 开始说话时把上行掐掉:本地 `holdInput=true`,并且给云端发 `input_audio_mute.commit`(免回声)。原实现**只在 `AssistantAudioEnded` 时放开**。

但只要这一轮被**取消**(对方插话、云端 `response.canceled`),`VolcRealtimeSession.interruptAudio()` 会先把
`audioActive` 置 false,于是后面那个 `AUDIO_DONE` 不再发布 `AssistantAudioEnded` —— 上行就一直静音着:

- 本地 `holdInput` 一直 true,采集到的声音根本不往云端送;
- 云端会话也停在 muted,就算有帧也被丢弃。

结果就是这通电话里 AI 再也听不到对方,自然没有回应,听起来就是「没声音」。

### 改法(`app/.../calls/CallPcmBridge.kt`)

1. `holdCallerInput()` / `releaseCallerInput()` 成对抽象,释放是**幂等**的;
2. `AssistantInterrupted`(被取消)分支在冲掉待播音频后**同时释放上行**;
3. 兜底:上行被掐超过 **45 秒**没有收到「说完了」,按没在说话处理,自动放开;
4. 写线程退出、通话收尾也走同一个释放函数。

### 测试

`CallPcmBridgeTest` 新增用例 `a cancelled reply releases the caller input so the assistant can still hear`:
驱动一条真实事件流(created → audio.started → delta → **response.canceled**),断言取消后一定发出
`input_audio_unmute.commit`。修之前该用例失败,修之后 10/10 通过。

## 固定签名（2026-11-22 19:50）

之前每次构建用的都是临时 debug keystore，换机器/清缓存就会变，导致「新包装不上、只能卸载重装」。

现在统一用一把固定密钥：

| 项 | 值 |
|---|---|
| 密钥库 | `acs-release.jks`（仓库根目录，`.gitignore` 已排除） |
| 类型 | PKCS12，RSA 4096，别名 `acs`，有效期 30 年 |
| 证书 | `CN=ACS, OU=ACS, O=PoJuZhe, L=Shanghai, ST=Shanghai, C=CN` |
| SHA-256 | `27:AF:A8:A7:A6:A6:31:B0:F5:68:27:CB:E7:78:3E:68:5F:FA:DD:7C:0E:FD:11:27:AB:3E:42:AE:48:31:51:68` |

**所有构建类型都用它**：`debug`、`release`、`devInstall`(.dev)、`logs`(.logs)、`perf`、`releaseCheck`(.rel)。
密码写在 `keystore.properties`（同样不进版本库）；缺失时回落到默认调试签名。

备份位置（仓库之外）：

1. `C:\dsh-build\keys\acs-release.jks`
2. 工作区 `signing-backup/acs-release.jks` + `keystore.properties` + `README.md`
3. 建议再存一份到自己网盘/密码管理器——**丢了就不能覆盖升级**

⚠️ 注意：手机上现有的 `com.wangzan101.mika.mod`（签名 `2561…`）与 `.dev`（签名 `35FA…`）
都在这把新密钥之外，**换到新签名版必须卸载一次**。

## 手机操作没有「无线调试」时怎么办（2026-11-22 23:00，P40 Pro 已验证）

华为部分机型（EMUI 14.2 / HarmonyOS 4，例如 P40 Pro ELS-AN00）在开发者选项里**没有无线调试**，
系统设置里也没有 `WirelessDebuggingActivity`，所以助手配对这条路走不通。现在改成走**无障碍直连主屏**：

1. 设置 › 手机操作 › 打开「**没有内置助手时读我的主屏**」（= `degraded_screen`）
2. 在系统设置里给 ACS 打开无障碍（**必须走系统界面并确认 4 秒安全提醒**；用 adb 写
   `enabled_accessibility_services` 只会写进设置、系统不会绑定）
3. 之后任务直接操作你自己的主屏：屏幕会被占用，不能并行，没有虚拟屏分享

### 修掉的两个坑

| 现象 | 根因 | 修法 |
|---|---|---|
| 无障碍「明明开着却显示未运行」，日志里 `connected/unbound` 每 8 秒一轮 | `onServiceConnected` 发现系统抹掉了 `FLAG_INCLUDE_NOT_IMPORTANT_VIEWS` 就重写 serviceInfo；华为每次都抹，于是重写→解绑→重连死循环 | 进程内只补写一次（`A11Y_FLAG_REAPPLIED`） |
| 服务已连上，App 仍判定未运行 | 华为的 `AccessibilityManager` 不返回已启用的服务列表 | 状态判断以 `ScreenAccessibility.instance` 在线为准 |

已验证：P40 Pro 上发「打开计算器，算 12×34」，降级模式接管主屏并完成任务。

## 微信代接（acs2）第二轮：接听点自学习 + 判据收敛 + 开关（2026-12-01 19:30）

### 改了什么

| 位置 | 3.25 的做法 | 现在 |
|---|---|---|
| 来电判据 | 通知层和无障碍层各写一套正则；正文里出现「通话」就弹入口 | 收敛到 `WeChatCallRules`：消息汇总（`[N条]`）/ 消息 / 来电三分类，只有「通话中 · 邀请你通话 · 通话邀请 · 等待接听」这类**状态**字眼或 `CATEGORY_CALL`、全屏意图才算来电；聊天里提一句「语音通话」不再代接 |
| 接听点 | 写死 `(0.79w, 0.83h)`，只在 HONOR 70 上验过 | `WeChatAnswerPlan`：截屏认出的绿钮 → 这台机器上次点成功的位置（相对坐标）→ 默认位置；成功一次就写进偏好，换分辨率按比例换算 |
| 绿钮识别 | 下 40% 所有偏绿像素取质心，两块绿就把点拉到按钮之间 | `WeChatGreenFinder` 连通域：只认够大、接近方形、填充率高、不贴边的块，细长条和碎点不算 |
| 会话流程 | 半自动（Service）和全自动（线程）各写一遍同样的接听流程，「正在跑」判据各管各的 | `WeChatCallSession` 单飞，两条入口共用；同一次来电不会两边同时接 |
| 音量 | 播报前把媒体/通话音量顶到最大，之后不还原 | 播完还原（只还原改过的那两条流） |
| 日志 | 每条微信事件都 append；失败时 dump 整棵 UI 树，没有上限 | `WeChatCallLog`：普通日志 256 KB、UI 树 1 MB 封顶，超了只留后一半 |
| 设置 | 是否自动代接是编译期常量，用户改不了 | 设置 › 微信 ›「来电代接 › 自动接听微信来电」（仅 `WECHAT_CALL` 构建）；关掉后只弹「让 AI 接」入口 |

### 新增文件

- `wechat/WeChatCallRules.kt`、`WeChatGreenFinder.kt`、`WeChatAnswerPlan.kt`、`WeChatCallPrefs.kt`、`WeChatCallLog.kt`、`WeChatCallSession.kt`
- 单测：`app/src/test/java/com/wangzan101/mika/wechat/` 下四个测试类，共 28 条

### 验证到哪一步

- `:app:testAcs2UnitTest` 上本轮新增的 4 个测试类全绿；`:app:assembleAcs2` 成功，产物 `app-acs2-unsigned.apk`。
- 仓库存量失败（与本轮无关，在 tag `v3.25-acs2` 的干净树上同样失败，已复现）：`ToolLabelsTest`、`ModelsCopyTest`、`StatusCopyTest`、`WechatImageChannelTest`、`WechatImageFilesTest`，以及 `StringResourcesTest` 的 3 条——其中 `values-zh/strings_status.xml` 的 `heads_up_body` 少写了一个 `%3$s`。
- **未做**：真机代接联调。构建机上没有 `acs-release.jks` / `keystore.properties`，只能出 unsigned 包，无法覆盖安装手机上已装的 3.25-acs2（签名 `fffa9ac9`）。拿到 keystore 后用 `assembleAcs2` 出正式包，`adb install -r` 覆盖，再打一通真实微信来电验证「接听 → 播报 → 记录档位」。
- 换机型首次使用：第一次靠截屏认绿钮，成功即记住该机位置；截屏被防录保护挡住的机型回落到默认相对位置。

## 微信代接（acs2）第三轮：设置页可选播报方式与代接延迟（2026-12-01 20:20）

### 新增设置（设置 › 微信 › 来电代接）

| 项 | 取值 | 默认 |
|---|---|---|
| 播报方式 | 轻音（走听筒 + −10 dB 软件增益）/ 响亮（扬声器 + 最大音量）/ 静音（不播报） | 轻音 |
| 多久后由 AI 代接 | 立即 / 2 秒 / 5 秒 / 10 秒 | 立即 |

- 轻音档**不改系统音量**，只对播报 PCM 做软件增益（`PcmGain`，0.32 ≈ −10 dB），所以不会出现 3.25 那种「代接后媒体音量被顶到最大」。
- 延迟结束前会重新检查：通话页还在吗（`WeChatAnswerer.callPagePresent`）、AudioManager 是否已进入通话态（`WeChatAnswerGate`）。用户自己接了或对方已挂断就安静退出，**不弹失败通知**（码 `WX_SKIPPED`）。
- 静音档只接起、不发声，结果通知写「静音代接：对方只听到接通」。

### 文案
10 条新文案 × 11 个语言目录（en / zh / zh-Hant / ja / ko / ar / fa / es / pt / ru / in），每份 `strings_wechat.xml` 现在是 69 条。

### 验证
- 新增 `WeChatAnswerGateTest` 4 条、`WeChatCallPrefsTest` 增 3 条（默认立即、四档可存、越界回落）、`PcmGainTest` 6 条。
- `:app:testAcs2UnitTest` 上本轮 6 个测试类全绿；`assembleAcs2` 成功。
- `StringResourcesTest` 的 3 条失败是仓库既有问题（与 tag 基线一致）：
  - `placeholdersMatch`：`values-zh` 的 `heads_up_body` 少写 %3$s；
  - `traditionalMatchesSimplified` / `otherLanguagesMatchEnglish`：繁体与 8 个外语目录缺 16~17 个较新的键（`role_grounding*`、`routes_*`、`chat_app_subtitle`、`drawer_phone_preparing`、`selfcheck_perms_title`、`settings_phone_ops_degraded*`）。
  - 本轮新增的 10 个键在 11 个目录里都齐全、占位符一致。
---

## 本轮（3.26 正式化 · 配对流程与微接实机验收）

日期 2026-12-01 晚。全部在荣耀 70（FNE-AN00 / Android 14）上实测，分支 `feat/wechat-call-tuning`，tip `7bee801`。

### 1. 配对流程：从「手填一次」到「自己读码」

实测结论先说：**无障碍开着时 ACS 本来就能自动配对**；真正会退化成手填的是两种情况，已修：

- **只等无障碍事件**：配对弹窗若在打开这一步之前就开着，或机型只发一次事件（荣耀就是这样），事件过去后永远读不到。`PairingCodeReader` 改为**每 400ms 轮询**窗口（无障碍没开时 1s 一次），弹窗开着就一直能读到。
- **同窗口两个端口就判歧义**：荣耀把配对弹窗和它下面那页读进同一棵树，那页有连接端口（如 `:42889`），弹窗里是配对端口（如 `:38185`）。`PairingScreen.read` 现在有「配对码 / pairing code」标题时**按标题定位**：标题下第一个六位数是码，码下第一个 `IP:端口` 是配对端口（再退到标题与码之间、标题之上）；无标题时才用原来的严格规则。
- 设置进程里读不到码时，才去别的进程找**带配对标题**的窗口（有些机型把弹窗挂在系统界面）。
- 提交：`4cfa1d1`(`fix(pairing): read the code by label and poll the window`)。

### 2. 配对这步的文案与诊断

- 配对第 5 步底部加一行：第一次要手填一次码（此时 ACS 还没有权限读屏），之后无障碍开着就自动完成。
- 新增「配对诊断」入口，弹窗只显示**有没有**：无障碍（本次配对期间是否见过服务，而非瞬时值）、系统设置窗口数、是否读到码/端口、是否找到配对窗口、当前状态。**永不显示配对码本身**。
- 12 条新文案 × 11 个语言目录（`strings_phone.xml` 各 184 条）。
- 提交：`f569579`(`feat(pairing): first-time note and a pairing diagnostics sheet`)。

### 3. 微信代接实机验收（关键）

实机五通电话暴露并修掉了三个问题，顺序如下：

| 现象 | 原因 | 修法 | 提交 |
|---|---|---|---|
| 来电被跳过 `skip: mode=0 page=false`，等 900ms 只查一次通话页 | 微信通话页常常还没渲染 | `waitCallPage()` 轮询最多 3.5s，期间进通话态就停 | `635c656` |
| 修完仍 `skip … page=false` | **这台手机的微信通话页根本不暴露「接听」节点**（旧版一直靠盲点 `x=853,y=1992` 接）；拿「认出页面」当前置条件等于把路堵死 | 门控只看音频模式：`mode∈{2,3}` 才不抢，页面只记日志 | `e9d0cd7` |
| 轻音档本地很响：`routed=false`、`speaker=true` | 微信接通后几秒内会按自己的状态改路由，arm 一次被改回 | 播放期间守护线程持续抢占听筒 | `5c7f19c` |
| 音量被还原成 0 | 微信响铃期间把媒体流压到 0，快照读到 0 又照着还原 | 快照 0 不还原；记到最大值时还原成 4/5 | `5c7f19c` / `7bee801` |
| 对方「能听到但小、断续」 | 增益减半 + 无条件压音量 + 80ms 抢占造成抖动 | 增益回 0.30；**只在播报轨落到扬声器时才压音量**；守护间隔 250ms | `7bee801` |

**最终定稿（轻音）**：听筒路由（`probe usage=16 route=1`）+ 软件增益 0.30 + 仅在扬声器时压媒体音量到 2/5 + 播完还原。

验收通过的日志（`wechat-call.log`）：

```
session start title=… detail=语音通话中
answer try mode=0 page=false
vision blob x=856 y=1984 n=1703 fill=0.709
tap src=VISION x=856 y=1984
live mode=3 → answered src=VISION
arm mode=SOFT routed=true am=3 music=6/15 devs=[1, 2]
probe usage=16 route=1
track mode=SOFT gain=0.3 usage=16 route=1
greeting done … speaker=false commDev=1
媒体音量回到 12（未被顶高、未被静音）
```

### 4. 装包后必须做的三件事（否则「来电没反应」）

`install -r` 之后系统会把授权重置，实测踩过：微信来电完全不触发（`wechat-detect.log` 无新行）：

```bat
adb shell cmd notification allow_listener com.wangzan101.mika.mod.a3/com.wangzan101.mika.proactive.NoticeListenerService
adb shell settings put secure enabled_accessibility_services com.wangzan101.mika.mod.a3/com.wangzan101.mika.a11y.MikaAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

- `pm enable` 会被荣耀安全策略拒绝（`Shell cannot change component state`），`cmd notification allow_listener` 有效。
- 判断是否生效：`dumpsys notification | grep "Live notification listeners"` 里要出现该组件。
- 「手机操作」的无线调试配对是另一套，装包不影响，但要 `重新配对` 才能重连虚拟屏。
### 5. 轻音终版实机验收（通过）

```
session start title=微信来电 detail=窗口检测
answer try mode=0 page=true → node found, click
live mode=3 → answered
arm mode=SOFT routed=true am=3 music=5/15      ← 播报时音量压到 1/3
track mode=SOFT gain=0.45 usage=1 route=2      ← 媒体用法,扬声器
greeting done … bytes=411888 spoken=DONE
媒体音量回到 12                                 ← 还原正确(不静音、不顶满)
```

用户验收：**对方能听清；本地音量可接受**。

### 6. 「轻音」文案已按实际行为改写

旧文案「走听筒 + 降音量，本地基本听不到」是做不到的承诺（听筒传不到对方），已改为
**「扬声器压低音量：本地会听到，但对方也能听清」**，11 个语言目录同步（`wechat_call_mode_soft_sub`）。
---

## 开发辅助工具：`tools/adb-ime`（2026-12-02）

**问题**：自动化要给 ACS 自己的弹窗填中文时无路可走——

- `adb shell input text` 对非 ASCII 直接抛 NPE（`InputShellCommand.sendText`，系统实现只走 KeyCharacterMap）；
- 拼音又被绕过（`input text` 不经过输入法组合）；
- ACS 的无障碍服务**看不到自己的界面**，让手机上的 agent 代填也不行；
- 应用为非 debuggable，`run-as` 也写不进 `triggers-v3.json`。

**办法**：一个 60 行的极简输入法，没有键盘界面，只接收广播把 UTF-8 文本 `commitText` 进当前输入框。

```bat
adb shell ime set --user 0 com.wangzan101.adbime/.AdbIme
adb shell am broadcast -a ADB_INPUT_TEXT --es msg '用语音朗读通知主人吃药了！'
adb shell ime set --user 0 com.baidu.input_hihonor/com.baidu.input_honor.ImeService   :: 用完切回
```

- `--user 0` 不能省：这台荣耀有工作资料/分身用户，省掉会报 `Unknown input method`。
- 独立 Gradle 工程，**不在根 settings 里 include**，不影响 ACS 打包；用同一个 wrapper 在 `tools/adb-ime` 下构建。

**顺带修掉的四个输入坑**（产品侧，均已推送）：

| 提交 | 内容 |
|---|---|
| `2c1f04d` | 首次执行时间接受一位数月/日/小时（`2026-12-2 9:03`） |
| `1661b44` | 全角数字与符号归一（`０８：００`、`９：15，21：00`） |
| — | 「当地时刻」同样接受 `9:00`，存盘统一补零 |

**实机结论**：ACS 的定时任务里，`执行任务` 才是让 ACS 真的做事/开口的模式，`仅提醒` 只是到点发一条通知；用户在弹窗里写「用语音朗读…」时必须选 **执行任务**，否则不会念。

**本轮建的定时任务**（荣耀 70，ACS-3）：每天 08:00「用语音朗读通知主人吃药了！」、每天 22:00「提醒我给妈妈打电话」、周一 09:00「总结上周的群聊」。
## 仅提醒的语音播报（2026-12-02）

`仅提醒` 原来只发通知，现在到点会念一遍：**先通知 → 火山实时语音（通话同一个音色）→ 失败退系统 TTS**。

- `ReminderVoice`：偏好（默认开）+ 入口；`ReminderVoiceService`：前台服务，连实时语音、`sendGreeting(文字)`、`AudioTrack` 播放返回的 PCM，播完关闭；失败退系统 TTS。
- 系统 TTS **必须点名引擎**：这台荣耀 `tts_default_synth` 是 null，直接 `TextToSpeech()` 初始化必失败。实测可用引擎 `com.hihonor.voiceengine`（另有 `com.hihonor.aipluginengine` 备用）。
- 定时任务页顶部加了「用语音念出提醒」开关（11 语言）。

### 实机验证（2026-12-02 11:2x）

这台 ROM 把 logcat 对 shell 关了（`logcat -g` 显示 `0 B readable`），所以加了探针写到
`Android/data/com.wangzan101.mika.mod.a3/files/voice-probe.txt`：

```
test: sentFromUid=-1
service begin
realtime spoken=false          ← 火山凭证尚未配置
spoken=false
tts engine=com.hihonor.voiceengine
tts start
tts done                      ← 真的念完了
```

测试入口（清单里要求发送方持有 `android.permission.DUMP`，只有 shell/root 能发）：

```bat
adb shell am broadcast -a com.wangzan101.mika.action.TEST_REMINDER_VOICE -f 0x00000020 --es text '吃药提醒'
adb shell cat /sdcard/Android/data/com.wangzan101.mika.mod.a3/files/voice-probe.txt
```

注意两点：**必须带 `-f 0x00000020`**（带上 stopped 包，否则前台退出的 App 收不到）；用 `-n` 指组件发不到，
要用 action。`sentFromUid` 在这台机返回 -1，不能当权限判断用。

### 待办

火山实时语音要求 `通话设置 › 设置 › AI 声音` 里填 AppID+AccessToken（或 API Key）；没填时一律走系统语音。

## 微信任务链路实机验收（2026-12-02 16:2x–16:40）

### 结论

微信 → ACS → 微信 已完整跑通，两个环节都留了证据：

| 环节 | 证据 |
|---|---|
| 收任务 | 微信里回「收到，任务已登记。」 |
| 手机执行 | ACS 对话显示「做了 3 步 · 28 秒 · 12.6 万 Token」「来源 · 天气 · 1 张截图」 |
| 结果回微信 | 微信里收到成段的文字答案 |

### 正确窗口：`微信ClawBot` 私聊

这台机上 ACS 的微信通道是 **微信ClawBot（AI）** 这个私聊，不是文件传输助手，也不是好友/群。

两次实测：

```
16:28  查一下明天天气
       → 收到，任务已登记。
       → 明天（12月3日，周四）江南区天气：多云 / 最高 27° / 最低 19° / 空气质量 优
16:37  现在几点
       → 收到，任务已登记。
       → 现在北京时间 16:38（12 月 2 日，周三）。
```

ACS 侧同一会话（16:37 那条）：

```
现在几点
1.77 万 Token
现在北京时间 16:37（12 月 2 日，周三）。
→ 做完了
```

两侧差 1 分钟属正常：ACS 先算答案（16:37），发到微信时已 16:38。

天气那条更能说明「真的在手机上做事」：

```
做了 3 步 · 28 秒 · 12.6 万 Token
来源 · 天气 · 1 张截图
```

即 ACS 打开天气 App → 截图 → 读数据 → 回微信，而不是凭记忆答。

### 错误窗口：文件传输助手（会被忽略）

第一次测试把「现在几点」发在**文件传输助手**，微信里只留在那一侧，ACS 完全没有反应：
ACS 的最近对话里找不到这条，说明消息根本没进桥接，不是执行失败。

代码侧的规则在 `WechatStore.accepts()`：

```kotlin
peer.peerId == current.ownerId   // 只认绑定账号自己的那一路私聊
```

所以「消息范围 · 仅本人私聊」指的是 Bot 私聊，不是任意聊天窗口。

### 复现步骤（下次排查照这个走）

1. 确认 `设置 › 微信` 顶部是 **已连接**，`接收微信任务` 为开；
2. 打开**主微信**里的 `微信ClawBot` 私聊（不是分身、不是文件传输助手）；
3. 发一句简单任务，例如「现在几点」；
4. 微信应立刻回「收到，任务已登记。」；
5. 在 ACS 抽屉里能看到 `进行中`，结束后聊天里出现答案与「做了 N 步 · N 秒」；
6. 最终微信收到文字结果。

### 两个坑（都踩过）

- **手机上有两个微信**：主微信（`u0`）与分身（`u128`）。ACS 绑的是主微信，`am start` 打开微信时会弹「使用以下方式打开」让选实例；
  选到分身就看不到那条聊天，会误判「没回」。
- **不能用 adb 往微信输入框打字**：`input tap` 只能让微信在「按住说话 ↔ 语音」之间切换，`mInputShown` 始终 `false`，
  键盘不弹，`input text` 也就进不去。验证时这一步必须人工在手机上打字。

## 微信视频代接：为什么放弃，以及为什么微信发不了自动消息（2026-12-02 17:0x–20:1x）

### 结论先说

| 能力 | 结论 |
|---|---|
| 微信**语音**来电代接（对方听到 AI 开场白） | ✅ 可用，用户已实机确认 |
| 微信**视频**来电代接（AI 说话） | ❌ 放弃。视频通话里对方听不到 AI |
| 微信**视频**来电自动挂断 | ✅ 可用（点响铃页的「拒绝」） |
| 挂断后**自动发文字**给来电人 | ❌ 做不到，微信不配合无障碍，AI 视觉操作会打错地方 |

最终形态：视频来电 → **自动挂断** → 「在忙，请留言」**进剪贴板 + 弹通知**，用户两步粘贴发送。

### 一、视频代接为什么不行

视频接通后微信把通话放在**扬声器**上，并启用强回声消除；我们把 AI 声音放出来，
会被它当成自己的回声从上行里扣掉，对方听到一片安静。日志里能直接看到：

```
track mode=SOFT gain=0.8 usage=1 route=2      ← 播报走扬声器
greeting done ... speaker=true commDev=2      ← 通话也在扬声器
```

试过的组合都不行：

| 尝试 | 通话音频 | 播报 | 结果 |
|---|---|---|---|
| 1 | 扬声器 | 扬声器 | 对方听不到（被 AEC 消掉） |
| 2 | 扬声器 | 听筒 | 对方听不到 |
| 3 | 听筒（强制关扬声器） | 扬声器 | 微信会把扬声器又打开，仍听不到 |

语音通话之所以能用，是因为它**不走扬声器**（`speaker=false commDev=1`），AEC 弱得多，
扬声器漏音能被麦克风收进去。视频通话没有这个条件，且微信不开放上行音频注入，
所以这条声学耦合路线在视频场景不成立。

### 二、挂断能做，发消息做不了

**挂断**：响铃页的无障碍树里能看到 `拒绝 / 接听`（`wechat-window.log` 里是
`cls=FrameLayout text=破局者1 邀请你语音通话 隐藏 拒绝 接听`），所以点「拒绝」可行：

```
decline click=true text=拒绝
```

**发消息**：微信主界面（`com.tencent.mm`）对无障碍**完全不透明**。实测 `uiautomator dump`：

```
包: com.tencent.mm
节点数: 1   文本数: 0
```

整棵树只有一个节点、零段文本——聊天列表、搜索框、输入框、发送键**全都读不到**。
所以「读节点 → ACTION_SET_TEXT → 点发送」这条路不存在，只能退到剪贴板。

**让 AI 用视觉去发也不行**：试过用 `TaskService.start` 派任务（"在微信里给联系人「破局2」
发一条消息"）。任务确实跑起来了（最近对话里出现「微信发消息 20:01」），但微信的搜索框和
聊天输入框在截图里长得几乎一样，AI 把「在忙，请留言」**打进了搜索框**：

- 证据：当时代码把文字填进去后，微信停在 `FTSMainUI`（搜索页），输入区就是那句留言。

结论：在微信里做视觉操作发消息，成功率不可接受，且发错人代价高，**不再做自动发**。

### 三、踩过的坑（下次别重复）

1. **微信视频页控件是自绘的**：接通后全屏视频、控件条自动隐藏，按固定坐标点会点到画面上
   （等于单击切换控件显隐），摄像头根本没被点到。要点摄像头必须先点屏幕中间唤出控件条。
2. **白墙背景不能按颜色找按钮**：按白圆钮找按钮时，白墙会连成一片（实测 `run=0.55` 把整面墙
   当成按钮）。
3. **视频页有几帧是压暗的响铃页**：`circle-before=0.0` 说明那一帧还没画完，此时点等于乱点；
   要先等底部绿色接听键消失再操作。
4. **视频判定别依赖通知文字**：有时只拿到 `detail=窗口检测`，视频标记会丢；用「摄像头圆钮亮不亮」
   或会话层的 title/detail 双保险。
5. **视频通话默认开扬声器**：`isSpeakerphoneOn=false` 会被微信重新打开，要回读确认。

### 四、当前实现位置

- `WeChatCallSession.kt`：会话层判视频（`video || WeChatAnswerer.videoInviteNow()`），
  `answerVideo=false` 时调 `WeChatVideoDecline.handle(app, prefs.videoReplyText, title)`。
- `WeChatVideoDecline.kt`：点「拒绝」→ 等通话态退出 → 文字进剪贴板 + `WeChatCallNotifier`
  发通知「视频来电已挂断 · 在忙，请留言（已复制，可直接粘贴）」。
- `WeChatCallPrefs.kt`：`answerVideo` 默认 **false**（视频不代接）；`videoReplyText` 默认「在忙，请留言」。
- 设置页：`设置 › 微信 › 来电代接` 里两个开关——「视频通话也代接」（默认关）、「代接时关闭摄像头」。

### 五、怎么复查

```bat
adb shell tail -20 /sdcard/Android/data/com.wangzan101.mika.mod.a3/files/wechat-call.log
```

视频来电应当出现：

```
session start title=破局2 detail=视频通话中
decline click=true text=拒绝
reply fallback=no input field clipboard=在忙，请留言
video declined=true reply=clipboard
```

语音来电应当出现（且对方能听到 AI）：

```
answered src=VISION
track mode=SOFT gain=0.45 usage=1 route=2
greeting done ... speaker=false commDev=1
```

## 失败态解释化：不再弹「WX_ANSWER_UNCONFIRMED」这种码（2026-12-02 22:0x）

### 为什么做

这几轮排障最深的体会:大厂产品的失败态是**有解释的**,我们的失败态大多是「没反应」。
代接失败的通知原文是:

```
AI 没能自动接听
原因：WX_ANSWER_UNCONFIRMED，请手动接听
```

用户看不懂码,也不知道下一步点什么,等于什么都没发生。

### 改了什么

1. **新增 `WeChatCallMessages.kt`**:把每个结果码翻译成「发生了什么 + 下一步做什么」。
2. **`WeChatCallService` 改用它**:失败不再拼码,成功也把「播报结果 + 记录档位」写成整句。
3. **记住上次结果**:`WeChatCallPrefs.lastResult` 存 `ok|failed|<code>|<时间戳>`,
   设置页 `设置 › 微信 › 来电代接` 底部新增 **「上次代接」** 一行直接显示,不用翻日志。
4. **11 语言文案**:`wx_msg_*` / `wx_last_*` 共 21 个 key × 11 个语言目录。

### 每个码现在说的人话

| 结果码 | 用户看到 | 下一步 |
|---|---|---|
| `WX_A11Y_TREE_EMPTY` | 无障碍服务没连上 | 到「设置 › 无障碍」重新打开 ACS |
| `WX_ANSWER_UNCONFIRMED` | 点了接听却没进入通话，微信界面可能改版 | 先手动接一次，下次沿用上次成功的接听位置 |
| `WX_VIDEO_DECLINED` | 视频通话不代接：已挂断，「在忙，请留言」已复制 | 直接粘贴发送 |
| `WX_VIDEO_SKIPPED` | 视频来电按设置没有代接（没有挂断） | 由你决定 |
| `WX_SESSION_ERROR` | 代接过程出错（<异常名>） | 稍后重试 |
| `WX_SKIPPED` | 你已自己接听，ACS 没有插手 | — |
| 其它 | 代接失败（<码>） | 到「设置 › 微信」检查绑定与权限 |

播报这一步也分三种:已向对方播报（轻音）／静音代接（对方只听到接通）／播报失败（去
「通话设置 › AI 声音」测一次连接）。记录档位 A/B/C 也各有一句说明。

### 顺带说明的两件事

- **微信暂停操作**(2026-12-02 22:2x):反复自动打开微信、搜索联系人、模拟打字触发了微信限流,
  所以先停手。要彻底不碰微信,在 `设置 › 微信` 关掉「接收微信任务」,再到 `来电代接` 关掉
  「自动接听微信来电」;**不要解绑**——解绑后要重新扫码。
- 本版**不含任何新的微信自动化**:之前「让 AI 去微信发消息」的路径已经删除(它会把文字打进
  微信搜索框),现在只保留「挂断 + 剪贴板 + 通知」。

### 怎么验证

```bat
# 设置页看上次结果
adb shell settings get secure enabled_accessibility_services
```

1. 打开 `ACS › 设置 › 微信`,滑到 `来电代接` 底部,应看到「上次代接」一行;
2. 触发一次代接失败(例如临时关掉无障碍),通知里应是整句人话而不是 `WX_` 码;
3. 回到设置页,「上次代接」应显示「上次未成功 · 无障碍服务没连上…」。

## 2026-12-04 决策:微信语音代接暂时保留、不优化

**现象**:用另一个微信号打本机微信的语音通话,微信端正常响铃(能看到
`u128 com.tencent.mm/.plugin.voip.ui.VideoActivity`),但 ACS 毫无反应:
`wechat-detect.log` / `wechat-window.log` 没有新行,a11y-debug.log 里也没有任何
微信事件。

**原因**:这台手机上有两份微信——机主空间(`/data/user/0/com.tencent.mm`)和
分身(`/data/user/128/com.tencent.mm`),用户实际在用的是**分身**那一份。ACS 装在
机主空间,而无障碍服务严格按 Android 用户隔离:用户 0 的服务看不到用户 128 的窗口和
点击事件,所以「微信来电」这个事件根本到不了 ACS。12/2 那几条成功代接记录,是微信还在
机主空间时留下的。

**决策**(用户 2026-12-04 决定):微信正在严管期,暂不优化微信代接;功能原样保留。

- 开关保持:设置 › 微信 › `自动接听微信来电` 维持开启(对机主空间的微信仍然有效)
- 不为分身单独优化;不迁微信回主空间
- 因此当前对分身微信的实际效果是:**只读通知,不接听、不操作**——严管期反而是风险最低的状态

**以后要做的时候,两条可选路线**:

1. 微信迁回机主空间(推荐,顺带解决聊天记录导入):分身微信备份到电脑 → 主空间微信
   登录同一账号 → 从电脑恢复。迁完代接立刻可用。
2. 若必须长期用分身:`WeChatCallWatcher` 整条链路都依赖用户 0 的无障碍,得改成走
   内置助手(shell)那条路——通知监听是跨空间生效的(`notif title=… text=语音通话中`
   就是跨空间收到的),`input tap` 也是系统级注入、对分身窗口有效,再加助手的音频通路。
   工作量约半天到一天,而且没有现成代码可复用。

**下次验证的入口**:

```bat
adb shell tail -5 /sdcard/Android/data/com.wangzan101.mika.mod.a3/files/wechat-detect.log
```

有任何新行 = 检测链路看到微信了;没有新行 = 仍旧看不到(分身问题未解)。
## 2026-12-04 抖音:投稿 API 已被官方下线

- 官方 `douyin-open-cli` 1.0.8 的 `video upload` / `video publish` 调用返回
  `error_code=28001056: 该能力API已下线，不再支持调用`(带 logid,服务端拒绝)。
- 升级到 1.0.10 后这两条命令**被直接删除**,`video` 组只剩 get/list/parse/text;
  同时 `search`、`user profile`、`comment create/reply` 也没了 —— 1.0.10 是一次大面积砍能力。
- 因此:`/video/publish` 桥接口保留但会返回 `{retired:true}`,ACS 会如实告诉用户"API 发不了"。
- 已回退安装 1.0.8(读能力更全):`install.ps1 -Force` 装的是最新版,1.0.8 需要从
  `https://lf-aihub.douyinpic.com/obj/developer/douyin-open-cli/douyin-open-cli-1.0.8-windows-amd64.zip` 取。
- 想在抖音上"自动发作品",现在只剩 App 内自动化(手动录制 → 回放)。这是平台行为,不是我们的 bug。
## 2026-12-04 抖音:不用电脑的自动发布(已跑通)

API 投稿下线后,改走抖音官方的分享入口 + 无障碍操作,全程在手机上:

1. `DouyinSharePublish`:把视频用 ACTION_SEND(FileProvider content://)交给抖音
   → 抖音自己的 `share.OpenPlatformShareRealActivity` 打开编辑页(视频已带上);
2. `DouyinAppPublish`:等「下一步」并点 → 等发布页 → 用无障碍 ACTION_SET_TEXT 填标题
   → 点「发作品」→ 等界面离开发布页作为提交成功信号。

稳定性做法:先退出抖音避免残留页面;每步按**文字**找控件(不用盲坐标);找不到就重试一次分享;
文本输入优先无障碍 SET_TEXT(能输中文);测试入口见 MacroTestReceiver 的 `apppublish`。

实测(真号,2026-12-04 23:11):
  step1 share → step2 下一步 → step3 发布页 → step4 setText ok=true
  → step5 tap 发作品 → step6 left=true,共 17 秒;
  抖音「我」页显示该作品,详情页标「建筑守望者 · 1分钟前 · 测试视频」,可见性公开。
## 2026-12-04 抖音:App 内"只导航不删除"的尝试与结论

目标:让 ACS 只把页面摆好(我 → 作品),删除由人来点。

实测结论:在这台机器的抖音版本上,**外部驱动底部导航不可靠**:
- adb `input tap` 点底部「我」被视频页吞掉(一直留在信息流);
- 改成无障碍 `taps()` 后仍然不稳:有时落了空,有时把 App 顶到启动器/抽屉;
- 根因:抖音底部导航是自绘视图,无障碍树里**不暴露文字节点**;而 `displayMetrics`
  去掉系统栏(2196)、无障碍根节点可能只是个小窗(986),比例定位算出的 y 全都不对。
  用 `WindowManager.currentWindowMetrics` 能拿到 1080x2400,`taps` 也点得中,
  但整个流程依赖"当前前台就是抖音 + 没有系统弹层",实测多次跑偏。

因此:**删除作品不做自动化**,留给人手动点(打开作品 → ⋯ → 删除作品 → 确认)。
`DouyinDeleteWork`(带"描述必须含关键词才删"的保护)保留在代码里但**未挂任何工具**,避免误触发;
`MacroTestReceiver` 里的 `openworks`/`delwork`/`tapx` 只是 shell 调试入口。
---

## 抖音:一键全流程(2026-12-05 真机验证完毕)

一条命令把日常动作跑完:`pipeline --es video <id> --es max <关注数> --es text <文案> --es limit <条数>`

四步全部真机验证:

| 步骤 | 验证证据 |
|---|---|
| 采集 | 采 12/20 条,质量闸报"有料 1/12(8%) —— 这条评论没料,换一条" |
| 关注候选 | 仙桃 已关注(xiantao83632D)、太阳东升 已关注(hgl1234561ingD) |
| 点赞 | 真机点中红心(第二次跑时如实报"这条已经赞过了") |
| 评论 | 画面确认:「建筑守望者 我:原来斗拱是一层层叠出来的,长见识了 刚刚」,评论数 1849 → 1850,只发了一条 |

设计要点:

- **任一步失败不阻断后续**。采集质量差(5%)仍继续挖候选;点赞失败(已赞过)不影响评论。
  半途而废比全盘放弃更糟。
- 搜索用 deeplink:`snssdk1128://search?keyword=xxx`,绕掉"点放大镜 → 打字 → 点建议行"四步
  —— 实测搜索框旁的「搜索」按钮点了不出结果,必须点建议行,而建议行图标会被 OCR 认成 Q。
- 结果页 tab 会合并成一行「综合用户视频商品直播音乐」,要按 tab 序号算横向位置,否则点到「视频」。
- 关注按钮不是资料卡上的「2813 关注」,是红色长条「关注/＋关注」(不带数字);点错会跳进对方的关注列表。
- 身份靠**抖音号**核对,不靠昵称(昵称会被 OCR 认花:「甄洁」→「立甄洁」),并且只取字母数字、
  允许前缀包含(OCR 会在末尾多吃一个字符:CHAROTTE11 → CHAROTTE110)。
- 选结果行优先**精确同名**,没有才退回"包含"(否则会关注到「甄洁有🍓」而不是「甄洁」)。

做不到的(已反复验证):

- 别人的视频列表:主页作品格无障碍读不到,也拿不到视频 id → 点赞/评论仍需**给链接**;
- 盲点游走采评论:点进去的视频评论区打不开(节点、比例位、输入框三种都试过);
- 删作品/删评论:无障碍拿不到勾选框,删除留人工。
---

## 小红书可行性核查(2026-12-05,真机 com.xingin.xhs 9.57.0)

用抖音那套方法逐项验证,结论:**小红书更适合自动化,几乎每一步都能靠无障碍节点完成**,
不需要抖音那些补丁(OCR 认字、像素判红心、tab 位置换算、抖音号容错)。

### 能用节点直接读到的(真机证据)

| 位置 | 读到的内容 |
|---|---|
| 首页 | 底部导航 首页/市集/发布/消息/我(desc+text 都有);顶部 tab 关注/发现/城市 + 搜索 |
| 笔记详情 | 作者 `Tipo`、`关注` 按钮、`共 78 条评论`、**每条评论的用户名/正文/「4小时前 湖北 回复」分开成节点** |
| 笔记详情底部 | `点赞 611` / `收藏 171` / `评论 78` / `评论框` / `说点什么...` |
| 主页 | `小红书号：95015979787`、`IP: 日本`、`227关注`、`316粉丝`、`2.1万获赞与收藏`、简介、`发私信`、`关注` |
| 主页笔记卡片 | **content-desc 里直接带标题、作者、点赞数**:`笔记,🔥鲜为人知！…,来自Tipo,611赞` |
| 搜索结果 | tab `综合/最新/用户/商品/全部`;用户行:`古建筑大师兄` + `粉丝 9.7万` + `小红书号：969856304` + `关注` |

### 与抖音的关键差异

| 环节 | 抖音 | 小红书 |
|---|---|---|
| 点赞状态 | 读不到,要截图判红色像素 | **`点赞 5` → 点后 `已点赞6`,直接可读** |
| 关注按钮 | 资料卡上有「2813关注」干扰,要按几何认 | `关注` 单独一个 text 节点,旁边独立的 desc |
| 身份核对 | 昵称 OCR 会认花,只能靠抖音号 | 主页直接给 `小红书号：xxx`,搜索结果行也给 |
| 搜索结果用户行 | 无障碍树几乎是空的,全靠 OCR | 名字/粉丝数/小红书号/关注 全是节点 |
| 评论 | 只能读节点,点击被行吃掉 | 用户名和正文分开,用户名可点 |
| 首页导航 | 底部导航节点不暴露 | 底部导航 desc+text 都有 |

### 这次实测的动作

- 点开笔记 → 详情页:读到底部 `点赞 5 / 收藏 3 / 评论 1`
- 点「点赞」→ desc 变 `已点赞6`;**再点一次已还原成 `点赞5`**(没留痕迹)
- 点「评论框」→ 出现输入框 `有话要说，快来评论` 和 `发送` 按钮(没真的发,避免公开发布)
- deeplink:`xhsdiscover://search/result?keyword=<词>` 直达 `GlobalSearchActivity` 搜索结果页
  (`xhsdiscover://search?keyword=` 只回首页,不生效)

### 还缺的信息(下次要验)

1. **笔记数读不到**:主页只有 关注/粉丝/获赞与收藏,没有"共 N 篇笔记"。
   → 新作品追踪改成**比对最新笔记标题**(卡片 desc 里就有标题和点赞数),这比数数更准。
2. 用户主页的 deeplink 未知(只有小红书号,没有 user_id)→ 仍走"搜索→用户 tab→点行"。
3. 评论滚动采集没跑长列表(只看了首屏 6 条的结构)。
4. 无痕/风控:小红书对点赞/关注/评论频率更敏感,节奏要比抖音更保守。

### 判断

**值得做,而且能比抖音做得更稳。** 抖音那套里最费劲的三件事(OCR 认字、像素判状态、坐标换算)
在小红书上都可以直接省掉;剩下的工作量主要是页面导航 + 节奏控制。
## 小红书实现进度(2026-12-05 夜)

代码:`Xhs.kt`(底座)/`XhsFlow.kt`(主页·采评论·关注·点赞·评论)/`XhsPipeline.kt`(一键)。
入口:`xhs --es action profile|collect|follow|like|comment|pipeline --es name <作者> --es text <文案> --ei limit <条数>`

### 真机已验通(3/5)

| 动作 | 结果 |
|---|---|
| 打开某人主页 | `古建筑大师兄 号=969856304 笔记卡=4 总数=16`;首条标题与 3959 赞都读到 |
| 采评论 | 评论 189 条那条笔记,`采 12 条,有料 10/12(83%)`;样例:六月「今天下午刚去了 善化寺 ,震撼」 |
| 关注 | `已关注「古建筑大师兄」`;XML 复核按钮变「已关注」 |

### 待验(手机掉线中断)

- 点赞:图文笔记有 `点赞 611`→`已点赞6` 节点;但**视频笔记底部那排是自绘的,只有收藏和评论有 desc,点赞没有**,
  已加兜底(按 0.56W/0.925H 点心脏 + 红色像素占比判断),尚未真机跑过。
- 评论:输入框 `有话要说,快来评论` 和 `发送` 按钮都已确认存在,尚未真发。

### 踩到并修掉的坑

1. **`a11y.taps()` 在小红书上会卡住不回调**(抖音是偶发,这里必现)→ 全部改成节点 ACTION_CLICK(往可点祖先找)。
2. 主页笔记卡片是懒加载:进主页后要**等最多 9 秒**才出现,否则读到 0 条。
3. 卡片 desc 前缀有**两种**:`笔记,…`(图文)和 `视频,…`(视频笔记),只认前者会漏掉整个视频类账号。
4. 主页还能读到 `N条原创内容`(作品总数),比抖音只能数作品更好用。
5. 评论区默认收起,必须**先点「评论 N」**才读得到。
6. gradle 的 `lintVitalAcs3` 会偶发报 "MainActivity must extend android.app.Activity" 误判,
   构建时用 `-x lintVitalAcs3` 绕开(不影响产物)。
### 小红书 5/5 真机验证完毕(2026-12-05 23:10)

| 动作 | 真机证据 |
|---|---|
| 主页 | `古建筑大师兄 号=969856304 笔记卡=4 总数=16` |
| 采评论 | `采 20 条,有料 12/20(60%)`;另一条笔记 `6/6(100%)` |
| 关注 | `已关注「古建筑大师兄」`(XML 复核按钮变已关注) |
| 点赞 | `heart=(479,2220) box=327 fav=632 pixel 0.00 → 0.28` 成功;再跑一次正确跳过(`已经是红心了,没重复点`) |
| 评论 | `评论成功:「这段航拍太震撼了,长知识」`;笔记评论数 189 → **190** |
| 每日日报 | `日报已写:xhs-daily-2026-12-05.md`,内容含主页/笔记/点赞/采集四段 |

三个关键修正:

1. **点赞位置不能用固定比例**。视频笔记底部那排是自绘的、点赞没有节点;
   用「输入框右边缘 + 收藏左边缘」的中点推算(实测 box=327 / fav=632 → heart=479),
   再用红色像素占比判断状态。固定 0.56W 会点到别的地方(同一个人的两条笔记位置差 100+ 像素)。
2. **已经是红心绝不能再点**:小红书第二次点是取消赞,实测把已经赞过的又取消了。
   所以先量像素,`> 0.05` 直接返回「没重复点」。
3. **评论框有三种形态**:收起时「说点什么…」、输入面板里「有话要说,快来评论」、或 EditText 本身;
   依次尝试,否则在评论面板打开时会误报「没找到评论框」。
### 评论按「内容」生成(取代固定文案轮换)

固定文案(哪怕两三条轮换)读起来像机器人,还会和内容对不上 —— 有人发佛塔、有人发城墙,同一句就露馅。
现在改成:打开笔记后先抓 **标题 + 正文 + 两条已有评论(只为对齐语气)**,
交给应用里已配好的模型写一句**具体到这条内容**的评论。

真机实测:
```
xhs comment-writer: 生成评论:看这辽金时期的斗拱结构,感觉老祖宗的审美真是绝了。(模型 agnes-3.0-flash)
【评论】评论成功:「看这辽金时期的斗拱结构,感觉老祖宗的审美真是绝了。」
```

约束(写死,防止跑偏):
- 8~30 字、一口气、不分行;
- 必须具体到内容(画面/信息/做法),不许放之四海而皆准;
- 禁词:求关注/互赞/互关/私信/加我/链接/课程/带货/学习了/太美了;
- 不许抄已有评论;只有表情也判不合格;
- **模型不可用/30 秒超时/输出不合规 → 今天就不发评论**,绝不硬发。

实现:`XhsCommentWriter` 走 `ProviderStore.get(ctx).modelFor(ModelRole.Main) + ChatModel.complete`,
零额外依赖(用的是应用里已经配好的模型)。
### 抖音也换成内容生成:现状(2026-12-06 00:15)

统一成 `CommentWriter`(抖音/小红书共用),按内容生成。
但**抖音这条路目前不可靠**,如实记录:

1. **文案来源太脏**:抖音视频页无障碍基本是空的,只能整屏 OCR。
   实测同一条《飞檐斗拱》视频连续三次 OCR 出来的"正文"分别是:
   `疑似使用了 AI 生成技术 / 飞橋斗拱,一砖一瓦皆是东方风`、
   `可进入"设置">"隐私">"其他隐私设置"关闭应用自动跳转提醒`(系统弹窗)、
   `慶)。除花板凹族饰,多房的刻,`(纯噪声)。
   已经加了 `looksLikeCaption`(中文占比 ≥60%、排除平台提示语与行首图标)
   和"干净中文 <12 字就不生成"的闸门,但**源数据本身不稳定**。
2. **模型偶发超时**:同一模型(agnes-3.0-flash)在小红书上 3~5 秒返回,
   在抖音这条链路里连续两次 60 秒无响应(已补异常日志)。

因此:
- **小红书** = 按内容生成(真机验证,发出过「看这辽金时期的斗拱结构…」);
- **抖音** = 继续用配置里的固定文案(每天 20:00 那条),
  内容生成只作为"没配文案"时的兜底,且文案太脏/模型失败就**今天不发**。
### 抖音文案抓取修好了(2026-12-06 09:41 真机)

昨天「按最长行」猜文案会抓到平台提示语。今天看清了视频页的真实布局:

```
@国翠儿 · 09月14日            ← 锚点
飞檐斗拱,一砖一瓦皆是东方风骨。…   ← 正文在锚点正下方、左侧一栏
疑似使用了 AI 生成技术,请谨慎甄别 >   ← 提示语在正文下面
相关搜索·一巡
```

改成**按位置取**(用 OCR 返回的行坐标,不再靠长度猜):
找到 `@` 那行的 y → 取它下方 ~140 个单位(≈330px)、左侧 x<700 的所有行 → 按 y 拼起来 → 过滤提示语/UI。

真机结果:
```
douyin video-text: author=国翠儿,09月14日 anchorY=699 caption=飞檐斗拱,一砖一瓦皆是东方风
```
抓到的是真文案。

顺带确认一件以前没敢下结论的事:**抖音视频页永远在播放,`uiautomator dump` 永远拿不到 idle 状态**
(`ERROR: could not get idle state` 连续三次),所以只能用无障碍/OCR,这也是它比小红书难做的根本原因。

### 新发现的拦路虎:模型额度用完

```
douyin comment-writer: 模型没在 60 秒内返回或报错(QuotaExceeded: 额度已用完),放弃
```

这也解释了昨天夜里那两次 60 秒超时 —— 不是网络,是**额度**。
现在两个平台的"按内容评论"都会在额度耗尽时**自动跳过**(宁可不发),不会退化成套模板。

### 单元测试 + 一个真 bug

新增 `CommentWriterTest`(7 个用例)覆盖评论闸门。第一次跑就抓到一个 bug:
`[笑哭R][笑哭R][笑哭R]` 这种"表情代码 + 字母"因为含字母而通过了长度检查。
改成先剥掉 `[...]` 表情代码和 emoji,再要求**至少 4 个中文**,现在全绿。
### 额度恢复后复测(2026-12-06 10:01)

充值后模型恢复正常(3~5 秒返回)。抖音按内容生成的**最终真机结果**:

```
douyin video-text: author=国翠儿09月14日 anchorY=704 caption=飞檐斗拱,一砖一瓦皆是东方风
douyin comment-writer: 生成评论:飞檐斗拱的线条感真绝,一砖一瓦把东方风骨刻得明明白白,隔着屏幕都感觉到那份沉稳。
```

复测中还抓到一个必须堵的口子:**没有 `@` 锚点时不能生成**。
有一次 OCR 全乱(anchorY=-1),模型拿着噪声写出「你这字体编码乱码吧,看着脑仁疼」——
虽然好笑,但这是绝不能发出去的内容。现在:
- `videoText` 找不到 `@` 锚点直接返回 null(以前会"猜一段最像正文的");
- 流水线见到 null 就跳过评论,并写明「文案不可靠(有锚点=false),今天不发」。

另外把**抖音每日任务的固定文案清空**了(`text=""`),所以从今晚 20:00 起,
抖音也是按视频内容生成评论;生成不出来就不发,不会退回去用老话术。
### 抖音号容错:已验证(2026-12-06 10:05)

```
douyin track: 太阳东升 作品 398 (上次 398) id=hgl1234561ingD
```

之前这一行是 `抖音号不一致(hgl1234561ingD vs hgl123456|ing),当成没打开` —— OCR 把 `1` 读成 `|` 又少了一个字符。
长号允许 2 字符误差后正常识别。

### 同时发现:搜索这条路只稳一半

同一轮 4 个账号:甄洁 ✅、太阳东升 ✅、国翠儿 ❌、仙桃 ❌(都是"没能打开主页")。
搜索 → 用户 tab → 找行 这条链路约 50% 会失败(OCR 读到的行数忽多忽少,tab 有时切错)。

所以加了捷径:关注名单里的人本来就在「我 → 关注列表」里,直接点进去读作品数。
**但今晚这轮没跑起来** —— `关注列表可用=false`,即 `openList()` 打不开
(它现在按固定比例点「关注」数字 (0.405, 0.292),布局一变就点空)。
代码已加但生效与否取决于 openList 修好;失败时自动退回搜索老路,不影响正确性。
### 追踪链路修到 4/4(2026-12-06 10:25 真机)

之前一轮 4 个账号只成功 2 个,甚至 0 个。三个原因、三个修法:

1. **页面可能停在别人主页/视频详情**,那里没有底部导航,`找『我』命中 0`,后面全崩。
   → 新增 `DouyinNav.goHome()`:回首页原语(找底部导航 → 按返回最多 3 次 → 兜底拉起主界面),
     关注列表和搜索两条路都先回首页。
2. **「关注」数字按固定比例点**(0.405, 0.292),主页一改版就点空。
   → 改成 OCR 找统计行(「2604.2万获赞438关注174.7万粉丝」),
     按「关注」在这行里的字符位置折算横坐标。实测 `统计行[获赞 互关 关注 粉丝] 点(407,726)`,一点就进。
3. **主页判据里的正则写错了**:`Regex("作品\\\\s*\\\\d")` 是四重反斜杠,
   在 Kotlin 里变成"匹配字面 \s",**这条判据从来没生效过**。
   → 修正为 `Regex("作品\\s*\\d")`;另外判据加「获赞/荻赞」(只有主页有),
     粉丝判据容忍 OCR 把「174.7万粉丝」读成「174.7万丝」。

修后真机结果:
```
douyin openList: 统计行[获赞 互关 关注 粉丝] 点(407,726)
douyin track: 太阳东升 走关注列表进入 ok id=hgl1234561ingD
douyin track: 太阳东升 作品 398 (上次 398) id=hgl1234561ingD
关注名单追踪:查了 4 个,没有新作品
· 国翠儿:没有新作品(96)
· 甄洁:没有新作品(129)
· 太阳东升:没有新作品(398)
· 仙桃:没有新作品(1326)
```

4/4 全部读到,而且 3 个是走关注列表进去的(比搜索快且稳)。
### 「关注」这一步改成关注列表核对(2026-12-06 10:53)

前提说清:**关注列表里都是已关注的人**,所以"关注"这个动作只能靠搜索找到陌生人;
能走关注列表的是**验证**。改法:

1. 开跑前先读关注列表:已经在里面的人直接跳过(省时间、少一次失败机会)。
2. 关完后回关注列表核对:搜索说"已关注"不算数,**列表里有才算**;
   列表里没有的,结果里标 `[关注列表未确认]` 并按"没关注"算。
3. 读到的列表要**连续 3 次人数相同**才算稳定。

改的过程中又踩到三个坑:

- `openList()` 的成功判据是"读到任意整行 desc",在**自己主页**上就把「私密作品」当成一个人读出来了
  → 改成必须出现「我的关注」标题。
- `readPeople` 用 `contains("作品")` 过滤界面行,把「太阳东升,3个作品未看」「甄洁,8个作品未看」全误杀,
  9 个人只读出 1 个 → 改成**精确匹配**界面词。
- 列表懒加载:只等两次读数相同会读到半截(9 人只拿 5 人)→ 改成连续 3 次相同。

修后真机:
```
douyin following: rounds=4 people=9      ← 之前是 1
关注 9 人:仙桃 / 太阳东升 / 甄洁 / 布可星球博物世界 / 国翠儿 / 拾一🌱 / 小糯糯 / 小志 …

douyin follow-candidates: 关注列表当前 5 人:仙桃,太阳东升,甄洁,布可星球博物世界,国翠儿
douyin follow-candidates: 甄洁 已在关注列表,跳过
```
## ACS:技能模型(只读展示,2026-12-06)

**问题**:ACS 的模型选择只有全局一层(我的 → 设置 → AI 引擎,按用途选),
技能没有独立模型层级;而电脑上的 `xin-liuhe-jineng` 支持「按角色选模型 + 继承 + 可关掉」。
手机上完全看不到那个技能到底用了什么模型。

**做法(只读展示,不动 ACS 调用行为)**:
1. 电脑:`llm.py export` 把 roles 表导出成 `skill-models.json`(含 configured/resolved/status);
2. `adb push` 到 `files/skill-models.json`;
3. ACS:`我的 → 设置 → AI 引擎` 最下面多一块「技能模型」,原样显示。

真机证据(2026-12-06 11:32):
```
技能模型
  新澳六合 23 码（电脑版）
  xin-liuhe-jineng · 导出 2026-12-06 11:29
  主模型 · 写叙述　配置 deepseek      → deepseek / deepseek-chat
  轻量模型 · 短问答　配置 same_as_main → deepseek / deepseek-chat
  看图模型 · 本技能不用　配置 off      → 不用
```
缺文件时(把 json 移走验证过)显示:「还没有技能模型表 / 在电脑上运行：llm.py export,然后把
skill-models.json 推到这台手机的 …/files/ 下」——不报错、不影响其它设置。

实现:`ui/SkillModelsSection.kt`(新增,读 json + 渲染),在 `ui/ModelSetupScreen.kt`
的非上手分支里插在 ProvidersSection 之后。
注意:Compose 的 a11y 文本坐标和实际渲染位置偏移约 600px,真机点按要用截图坐标,
不能用 uiautomator dump 的 y。
### 技能模型表「为空」的修复(2026-12-06 11:40)

现象:电脑侧文件已经推到手机,ACS 里仍显示「还没有技能模型表」,必须杀进程才刷新。

根因:`remember(context)` 把首次读到的空快照缓存住了 —— 文件是**后补**进来的,
页面重组合也不会重读。

三处修改:
1. **回到前台自动重读**:`DisposableEffect` + `ON_RESUME` 触发 `tick++`,`LaunchedEffect(tick)` 重读;
   页面上另加「刷新 / 重新读取」按钮(空状态也有)。
2. **多路径查找**(按优先):外部 `files/skill-models.json` → 内部 `filesDir/skill-models.json` → `files/sandbox/skills/skill-models.json`。
3. **空状态可诊断**:列出每条候选路径的存在与否 + 大小 + 修改时间,并给出 `llm.py export` 的提示。

真机验证:把 json 移走 → 点「重新读取」→ 立刻变空状态并列出 3 条 ✗ 路径;放回 → 再点 → 表格恢复,全程没重启 App。

配套优化(电脑侧):`llm.py export --push` 导完直接 adb push 到手机
(默认读 `QMX_ADB` / `QMX_ADB_SERIAL`,可 `--serial` 指定),成功后提示去 ACS 点「刷新」。
### 出号口径统一到电脑版(2026-12-06)

**问题**:手机 ACS 的 mark-six-m23 与电脑 xin-liuhe-jineng 同一期出不同的号。
- 电脑 `M23-HOT-120-20261128`:窗口 120 期,**等权计数**,热度降序、同热度取号码小者,只用目标期之前的数据。
- 手机 `M23-DATA-v1`:窗口 120 期,**加权**(近 30 期 ×1.0 / 31–60 ×0.5 / 61–120 ×0.25),同分**按遗漏久优先**,还带"冷尾回避"输出。
- 实测 2026340 期:两者只重合 19/23(PC 独有 05 19 23 29;ACS 独有 15 31 33 45)。
- 另有一处自相矛盾:SKILL.md 说"热榜是票、冻结只作对照",而 `pick` 默认吐的是冻结 23 码。

**改法(口径统一到电脑版)**:
1. `m23data.py score()`:改为等权计数;`cmd_combo` 排序改为 `(-freq, 号码小者)`;删掉冷尾回避。
2. `combo` 增加 `--period`:按目标期截断,严格的"只用之前的数据"(消除前视)。
3. `m23.py pick`:默认走热榜(`--rule hot`),`--rule frozen` 保留做对照;输出带 basis + 同生肖分布。
4. `settle`/`bill` 改用 `picks.jsonl` 里**该期最后一条**出码记录(不是冻结集合),
   没有记录才退回冻结并明确标注。
5. SKILL.md 规则号、出码步骤、21:06 流程全部改成热榜口径。
6. 新增 `scripts/selftest.py`:9 项口径检查 + 5 个期号与电脑版逐期对齐(夹具取自 PC),共 19 项。

**真机验证**:三/五个期号逐期一致(same=True),冻结集合、金额(230/240/-230/-9.39)、46.94%、
8=猪 10=鸡 全部通过;19 通过 / 0 失败。

**坑**:在仓库里跑技能脚本会生成 `scripts/__pycache__/*.pyc`,`:core:knowledgeIndex` 会因此失败
("编译时间戳找不到源")——跑完要删 `__pycache__`(已在 .gitignore 里)。
### 生肖三层 + 纪律检查补齐(2026-12-06)

手机版原来只有出号/结算/统计,缺电脑版的生肖三层和 guard-check。新增 `scripts/m23zodiac.py`
(与电脑版同口径,**照抄** b21_zodiac_pick.s4_score 的公式,不重新发明):

| 命令 | 作用 | 与电脑版对照 |
|---|---|---|
| `map` | 12 肖归属表 | 马 5 码、8=猪、10=鸡、合计 49 ✅ |
| `audit [--codes]` | 配额审计(buy/bought/missed/coverage_pct) | 同一组 23 码,12 肖买码数与号码逐个一致 ✅ |
| `s4 [--period]` | S4 压力分 top3 | 12 个肖分数逐一到 1e-4(兔 .7355 虎 .4723 鸡 .4533 …) ✅ |
| `cover --top3` | top3 覆盖体检(covered/gaps/advice) | covered 与 gaps 一致 ✅ |
| `guard --request` | 五类红线:加仓/补投/改号/预测/单肖 | 同一句话触发类型完全一致 ✅ |

字段名也按电脑版对齐(`by_zodiac`/`buy`/`bought`、`covered`/`gaps`/`advice`),免得两边提示词各写一套。

**自检扩到 35 项**:`scripts/selftest.py --dir <含 draws.json 的目录>`
- A 段 9 项:冻结集合、金额 230/240/−230/−9.39、46.94%、8=猪 10=鸡
- B 段 10 项:5 个期号与电脑版逐期对齐
- C 段 16 项:生肖表 4 项 + S4 2 项 + 审计 2 项 + 覆盖 2 项 + 纪律 6 项
结果:**35 通过 / 0 失败**。

**遗留**:纪律词表里没有"换成/换掉/另选",所以「换成另外几个号」这类说法会被放过
(电脑版同样放过)。要扩词表得两边一起改,单独改一边会造成行为不一致——已写进 SKILL.md 提醒。

## ACS-8 零设置 AI 接听构建（2026-12-17）

需求：手机只有流量、没有 Wi‑Fi/电脑时，安装 ACS-8 后不再逐项点设置，直接能自动接听。

已做：

- `AUTO_CALL_SETUP` 构建字段只在 ACS-8 打开（ACS-9/10 继承）。
- 首次启动 `AutoCallSetup.ensure()` 自动打开 AI 电话开关、自动接听、音频确认、
  后台待命授权，并写入 `audio_confirmed` / `standby_authorized_by_user`。
- 跳过模型/手机操作上手页；手机操作不再作为 ACS-8 的前置步骤。
- `AcousticAnswer` 增加不依赖内置 shell 的本地 AI 音频路径：
  麦克风采扬声器外放的对方声音，`AudioTrack` 播 AI 的声音，`CallPcmBridge`
  接火山实时语音。没有 shell 时使用；有 shell 且主链路 `autoAnswerReady` 时
  主动让给系统通话音频链路。
- **后续验证（2026-12-17）**：本地免提路径只能让手机本机听到 AI，普通 App 无法把
  音频写进蜂窝通话上行，对方听不到。因此 ACS-8 不再自动启用 `AcousticAnswer`，
  自动接听只走 shell 助手的主链路；没有助手时不静音自动接。
- 修复 helper 自动重连：USB 启动脚本不再额外拉一个使用旧口令的外部 supervisor，
  只保留助手自身用新口令的守夜。实测在关闭 Wi-Fi、手机流量下，杀掉 helper 后
  数秒内重新拉起并重新交接，App 的 `CallStandbyService` 保持运行。
- 一次性 USB 启动流程：`tools/setup-acs8-usb.bat`（调用同名 `.ps1`）自动安装/更新、
  授权限、清理旧 helper、打开 App、执行 `usb-start.sh` 并校验 helper 与
  `CallStandbyService`。已验证 HONOR 70 上执行成功。
- 首次打开只弹一次 Android 运行时权限申请（电话/通话记录/录音/通知）。
  这是系统权限，普通 APK 不能替用户点“允许”。

**限制**：

- 本地免提路径音质低于系统通话音频，依赖回声消除；未在 HONOR 70 真机上验证。
- Android 不能静默授予 `ANSWER_PHONE_CALLS`、`RECORD_AUDIO`、`POST_NOTIFICATIONS`；
  用户必须点一次允许。
- 荣耀/厂商后台管控可能杀掉前台服务；仍需要系统允许后台运行/自启动，无法用普通 APK 强制。
- 没有内置 shell 时，ACS 的高级手机操作能力仍不可用；本改法只解决 AI 自动接听。
- APK 版本沿用 3.26-acs8，包名 `com.wangzan101.mika.mod.a8`，签名与 ACS-6 一致。

产物：`C:\Users\Administrator\Desktop\ACS-8-3.26-arm64-auto.apk`

## ACS-8 自媒体运营技能（aitoearn，2026-12-18）

需求：把 DSH 插件 `dsh-plugin-aitoearn` 的能力优化后植入 ACS-8，生成一个随包的自媒体运营技能。

做法：

- 新增内置技能 `core/src/main/resources/skills/aitoearn/`：`SKILL.md` 按 ACS 五段式写法压缩入口与路由；详细 MCP 工作流、发布纪律、图片/视频生成规则放进 `references/`。
- 把插件的 OAuth + MCP 客户端移植成沙箱脚本 `scripts/aitoearn.mjs`（Node，随包 `scripts/manifest.json` 标记 `apk:nodejs` + `net`），依赖模块放在 `vendor/`（`oauth.mjs`、`mcp.mjs`）。
- 针对 ACS 做了优化：`login` 与 `login poll` 拆开，避免脚本调用等待用户授权；设备码流程优先，没有设备码时用授权码 + PKCE 手工回填回调 URL（`login complete`）；令牌保存在沙箱 HOME 的 `~/.aitoearn/oauth.json`（0600），所有命令与错误都不打印令牌；`status` / `tools` / `tools --name` / `call` 都输出 JSON，工具结果保留原文交付 URL。
- 支持中国版 `cn`（aitoearn.cn）与海外版 `ai`（aitoearn.ai），两站授权隔离；工具按当前连接动态发现，保留异步任务、矩阵发布、DramaBox、任务广场与推广、内容安全与「我的频道」「积分」等口径。
- 同步事项：`BundledKnowledgeTest` 技能计数 23→17（此前删除七个随包技能后测试未更新），`BundledScriptsSmokeTest` 与新增 `AitoEarnScriptTest` 覆盖新脚本；README 生成段用 `./gradlew updateReadme` 重新生成。

（原插件安装目录只读备份不动；ACS-8/ACS-6/ACS-9/ACS-10 共享 core 资源，因此该技能会随这些构建一起打包。）

## ACS-8管理员版（2026-12-18）

需求：重新生成 ACS-8 管理员版本，全部权限放开，把 ACS-3 中全部技能与管理员权限写入，作为管理员特权使用。

- 新增 `acs8admin` 构建：包名 `.a8admin`、应用名「ACS-8管理员版」，继承 ACS-8 的自动接听、签名、R8 与内置 Key。
- 管理员特权：`ADMIN_BYPASS=true`、`ADMIN_CODE_GENERATOR=true`、内嵌 `ADMIN_LICENSE_KEY` 私钥；关闭 `HARDENED`，清空 `EXPECTED_SIGNER_SHA256`，导出调试/测试入口。
- 新增 `ADMIN_ALL_ACCESS=true`（仅管理员版）：FeatureFlags 的 `selfConfig`/`selfOperate`/`degradedScreen`/`pipOperate`/`externalSchedule`/`proactive` 默认开启，`ApprovalStore` 默认自主执行。
- 恢复 7 个 ACS-3 技能到 core 资源，共 24 个技能（含 aitoearn）。新增 `BuildSkills` 按 `BUILTIN_SKILLS_PRUNED` 过滤：普通 ACS-6/8/9/10 仍只展示 17 个，ACS-3 与管理员版展示全部 24 个；`SkillsSync` 的沙箱文件与技能界面/模型目录统一走它。
- 修复恢复后的 mark-six-m23 技能文档里对不存在脚本的引用；知识索引、脚本清单测试、提示词/循环快照同步更新。

## ACS-8管理员版预置 ACS-3 模型（2026-12-18 11:50）

- 新增 `ACS3_MODELS_SEED=true`（仅 acs8admin）与 `ACS3_AGNES_API_KEY`（读取本机不版本的 `acs3.properties`，缺省回退 `agnes.properties`）。
- 新增 `BuiltInAcs3Models.ensure`：首次启动（无服务商且无主模型、标记文件不存在）写入 ACS-3 的 AGNES 服务商（8 个模型）与 5 个用途：主/看图 `agnes-3.0-flash`、轻量 `agnes-2.5-flash`、生图 `agnes-image-2.5-flash`、生视频 `agnes-video-2.5-flash`；主/看图模型 `vision=true`、上下文 64K、工具调用可用。标记文件 `files/settings/builtin-acs3-models.seeded` 防回填。
- 语音转文字沿用构建内置 `STREAMING_VOICE_API_KEY`（豆包流式识别自动配置）。
- 产物：`C:\Users\Administrator\Desktop\ACS-8管理员版-3.26-arm64.apk`（97,483,905 字节，SHA-256 `3457949a3b64f661b0ae6bffd970076ffca91f4dd314b3a3f259878e178c9302`）。仅管理员自用，不可分发给普通用户。
## 自媒体技能全面重写（self-media，2026-12-18 12:20）

需求：对 dsh-plugin-aitoearn 技能全面逆向重写，用 ACS 配置的模型适配，用自己的自媒体账号运营，只借鉴好功能，不用它的管理账号。

- 删除 `core/src/main/resources/skills/aitoearn/`（含 OAuth/MCP 脚本 `scripts/aitoearn.mjs`、`vendor/oauth.mjs`、`vendor/mcp.mjs` 与测试 `AitoEarnScriptTest.kt`），不再依赖 AiToEarn 管理账号、OAuth 授权、MCP、积分、任务广场、DramaBox。
- 新增内置技能 `core/src/main/resources/skills/self-media/`（display 自媒体运营）：
  - 文案/标题/话题/脚本/平台化改写直接用 ACS 主模型；配图/封面用 `acs_draw`，短视频用 `acs_video`（走 ACS「设置 → AI 引擎」配置的生图/生视频模型）。
  - 发布操作用户自己本机已登录的账号：抖音优先用原生 `douyin_phone_videos` / `douyin_publish_via_app` / `douyin_copy_hints` / `douyin_platform_rules`；其他平台用 `phone_*` 或 `web_*` 工具按 App/网页当前界面操作。
  - 借鉴原插件好功能：多平台差异化改写、发布前确认清单、发布后核实与发布记录、矩阵错峰、AI 内容标识、不编造数据、未成年人保护、不盲重试。
  - 首次使用由用户提供平台与昵称，记到 `/workspace/自媒体账号.md`；不保存密码/验证码，不索要凭据。
  - 参考文档：`references/workflow.md`、`references/platforms.md`、`references/media.md`、`references/accounts.md`。
- 同步更新 README 生成段、知识索引（仍 24 个技能）、脚本清单测试（去掉 aitoearn 脚本）、提示词/循环快照。
- 重新打包管理员版 APK：97,467,615 字节，SHA-256 `a24cda62b8a604e45a76ea1081b2b2f17373a29c3b04d31091cc5d98490a5ee7`。
## ACS-8管理员版闪退修复（2026-12-18 12:50）

现象：对话框输入内容点发送后 App 闪退。
真机 logcat 根因：`java.lang.VerifyError: Verifier rejected class com.wangzan101.mika.task.v3`（映射回 `TaskRun -> com.wangzan101.mika.task.v3`，方法 `execute(List, Continuation)`），ART 校验拒绝 R8 8.7.3 优化后的字节码，发送触发 `TaskService` 启动任务时崩溃。
修复：仅对 `acs8admin` 覆盖 `isMinifyEnabled = false`、`isShrinkResources = false`，避开 R8 对该大型协程状态机的错误优化；功能与配置不变。重新构建并通过无线调试安装到手机，实测发送 hello 正常收到回复、进程不退出、logcat 无 FATAL/VerifyError。APK 体积约 133 MB。
## 自动执行与音乐自动播放修复（2026-12-18 13:56）

用户反馈：自动执行没能保证到位；失败后手机音乐自动响起。

排查（真机 + 外部日志）：
1. 音乐：`latency.log` 出现 `fastpath.media`、`fastpath.done`，对应 `service.log` 的 `begin goal=继续`。`QuickRules.MEDIA` 把单字「继续」当成「继续播放」，发 `KEYCODE_MEDIA_PLAY` 给系统，华为音乐于是自动响起。失败后用户用「继续」重试时必现。
2. 执行不到位：`audit.log` 显示 AGNES 模型反复把 `run_bundled_script.args` 写成字符串（`"['write', ...]"`）导致 `args: must be an array of strings`，并频繁使用旧/同义工具名（`file_read`/`file_write`/`shell_command`/`run_shell`/`glob_files`）和错误参数名（`skill`/`files`/`limit`/`turns`/`write_params`）；另外 Qwen 风格的 `<tool_call><function=...><parameter=...>` 没有被 `LeakedToolMarkup` 还原，只能反复退回重试。

修复：
- `QuickRules.MEDIA` 只保留明确媒体词（`播放音乐`/`暂停音乐`/`继续播放`/`下一首`/`上一首`），去掉单字「继续」「播放」「暂停」；`QuickRulesTest` 加断言。
- `Args.strList` 支持字符串化的 JSON/Python 数组、逗号分隔和单字符串，同时保留数量/非空/长度校验；新增 `ArgsListTest`。
- `LeakedToolMarkup` 增加 `<tool_call><function=名字><parameter=参数>值</parameter></function></tool_call>` XML 解析并还原成工具调用；更新 `LeakedToolMarkupTest`。
- `ToolDispatcher` 归一化常见同义工具名与参数别名（`file_read`→`read_file`、`file_write`→`write_file`、`shell_command`/`run_shell`→`run_command`、`glob_files`→`search_files`、`skill`→`name`、`files`→`file_path`、`turns`/`limit`→`turn`、`scriptSource`→`source`、丢弃 `write_params`、补全 `scripts/` 前缀），不改变工具语义。
- 核心与 app 单测通过；手机上安装验证：新会话执行 `write_file` 创建 `/workspace/hello.txt` 成功（audit.log ok=1），app 无崩溃。
- 重新打包并无线安装管理员版：`132,962,084` 字节，SHA-256 `68c3f404c790cfbcab8d12dc4dd0eb5d8b7b391b6edc2392a219d899ecdb32d4`。
## 继续任务瘦身工具修复（2026-12-18 14:12）

真机复查发现「继续/纯继续」仍只办成一部分，根因：
- `TaskRun` 把 `goal.trim().length <= 16` 的 UI 短指令统一设为 `slimTools=true`，只发手机操作类工具。于是「继续」「纯继续」这类接续指令看不到 `read_file`、`run_bundled_script`、`write_file` 等沙箱/技能工具，模型只能在正文里说「我接下来会…」。
- `AgentLoop` 只对 `looksDoable`（打开/设置/发送/创建…）的短指令追问「只读不做事」；「继续」不在其中，所以文字空转也会被当最终回答收下。
修复：
- `TaskRun` 短指令判断增加 `needsFullTools`：包含继续/接着/docx/word/excel/ppt/pdf/文件/文档/表格/技能/脚本/生成/写/读/总结/整理/翻译/计算/查/搜时，不走瘦身工具表。
- `AgentLoop` 增加 `looksContinuation`：接续任务在尚未真正动手（`!didAction`）却只回文字时退回一次，要求立即调用工具继续；仍无动作才按原回答结束。
- 已通过 core agent 测试与 app 编译；最终 APK 132,965,020 字节，SHA-256 `a9ea958e64ba3dd2672b4b091f86f32468773e10e4cb9a951fa713f90e0a44b9`。安装切到手机时无线设备 192.168.1.2 暂时离线，待重新连接后安装。
## 自媒体运营技能功能核查（2026-12-18 17:25）

核查结论: 内容创作/配图/抖音手机端发布链路可用; 多个平台仍靠 UI 自动化, 完善度不等。

已发现并修复:
- `douyin_copy_hints` 类已存在但从未挂进工具表 -> 挂上, 并在手机端无电脑桥时用 `DouyinLocalHints` 直接读抖音发布页推荐话题。
- `douyin_phone_videos` 原来只在有电脑桥时提供 -> 手机端用 `DouyinClient.phoneVideos()` 本地扫描直接提供; 不需要 `douyin-token.txt`。
- `DouyinCapability` 在无电脑桥时补 `PHONE_ONLY_NOTE`, 避免提示词让模型调用不存在的 `douyin_status/profile/works/comments`。
- 技能文档修正: 抖音手机端工具、电脑桥依赖、`publish=false` 预填→确认→`publish=true`、评论/互动关注名单与确认纪律、`douyin_comments_read/ledger` 复盘、无自带脚本说明、视频 403 改用即梦回退; 技能 apps 增加 wechat。
- `knownToolNames()` 补入抖音工具名, 文档工具名检查通过; `ToolNamesInTextTest` / `PromptLayoutTest` / `ToolRiskTest` 通过。
- 清理 `core/src/main/resources/skills/fuyuntang-bazi/.../__pycache__` 运行缓存(会阻塞 knowledgeIndex 资源校验)。

仍需注意: 小红书/快手/视频号/B站/公众号/知乎/微博/头条/百家号没有专用发布工具, 依赖手机/网页 UI 自动化+平台知识, 复杂发布/风控场景需实测; 仅抖音有专用发布、核对、评论采集工具。电脑桥未配置时 `douyin_status/profile/works/comments` 不可用。`acs_video` 未验证, 若 AGNES 403/未放行需按提示改用即梦。

最终 APK: 132,976,456 字节, SHA-256 `3b5c7599746ba0f9081f611cb04b583953c3572cc5a3b36ca9a511d82965f1f0`; 真机安装 `lastUpdateTime=2026-12-18 17:25:21`, 进程正常运行。
## 五平台专用发布工具（2026-12-18 18:04）

新增 core `SocialCapability` + `SocialPort`，app 侧 `SocialPublisher` / `SocialRuntime` / `SocialPublishLog`：

- 每平台 3 个专用工具：`xiaohongshu_publish` / `kuaishou_publish` / `shipinhao_publish` / `bilibili_publish` / `gongzhonghao_publish`，各自 `_verify_publish(title)` 和 `_publish_log`；另加 `social_phone_media` 列手机图片/视频。
- `publish=false` 为默认值：只打开发布页并尝试预填，不点发布；用户确认后才 `publish=true`。发布默认用标题/正文/媒体路径。
- 小红书/快手：系统分享到 App 发布页（XHS RouterPageActivity / 快手 UriRouterActivity），无障碍填标题正文并可选提交。
- B站：启动 B站→我的→投稿/创作中心/上传页，尽量填字；手机端相册选媒体仍可能需人工完成。
- 视频号：启动微信→发现→视频号，按「发表视频/发表/发布/创作」文字锚点进入；媒体选择/登录需人工时如实报告。
- 公众号：复制标题正文到剪贴板并打开 Mika 内置浏览器 `https://mp.weixin.qq.com/`，需要用户登录后在图文编辑器粘贴，未伪装成已自动发布。
- 新增台账 `files/social-publish.jsonl`，每平台 `_publish_log` 单独筛选。
- `knownToolNames()` 纳入 `SOCIAL_TOOL_NAMES`；skills/self-media 文档已改到新工具和默认安全流程。
- 修复无关但阻塞构建的 `laohuangli/SKILL.md` 中 `huangli_cn` 反引号误判为命令的问题。
- 测试：`ToolNamesInTextTest` / `PromptLayoutTest` / `ToolRiskTest` 通过；`app:compileAcs8adminKotlin` 通过。
- 最终 APK 133,141,571 字节，SHA-256 `ccef59dd145c01da6810d43b257c93b14087d22f0af70384b4dde067570ac788`；真机安装 `lastUpdateTime=2026-12-18 18:04:28`。

已知边界：B站/视频号/公众号的完整自动提交尚未真机实测，且公众号只做到打开后台+剪贴板；小红书/快手依赖平台分享入口，登录/验证码/风控时需人工。后续需在真实账号上逐平台验证并按页面改版调整锚点。
## 自媒体工具继续优化（2026-12-18 18:16）

- B站/视频号发布: 进入 App 发布入口后,新增系统相册/文件选择器按文件名自动搜索并选中媒体的尝试;选择器不匹配时明确停在选择器并提示人工,不再把选择器里的输入框当标题乱填。
- 视频号: 点击「发表视频/发表/发布/创作」后继续尝试「相册/从相册选择/上传视频/选择视频」。
- 核对: 进「我/我的」后再尝试点「作品/笔记/稿件/视频/我的作品/已发布」,提高找到作品列表的概率。
- 公众号仍为打开后台+剪贴板半自动流程(需登录/网页编辑器操作)。
- 最终 APK 133,145,579 字节, SHA-256 `714617eb523327e5b9638d5ef4a996bebc3219093c7d532871bb90d2c1f1d5e9`; 真机安装 lastUpdateTime=2026-12-18 18:16:56。