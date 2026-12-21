# ACS-8 / ACS-6 2026-12 变更

## 删除的内置技能

以下七个随包技能已从 `core/src/main/resources/skills` 删除，ACS-6 / ACS-8 安装包都不再包含：

- 施工方案生成 `construction-scheme`
- 福运堂八字 `fuyuntang-bazi`
- 金镖门风水 `jinbiao-fengshui`
- 新澳六合 23 码 `mark-six-m23`
- 新澳六合生肖 `mark-six-zodiac`
- 三僚风水 `sanliao-fengshui`
- 形气风水 `xingqi-fengshui`

首次启动/升级后，`SkillsSync` 会用剩余内置技能整体替换沙箱技能目录，旧技能不再出现在技能列表。

## 新增内置技能

- 自媒体运营 `self-media`：本地化重写技能，使用 ACS 已配置的主模型/生图/生视频模型创作内容，操作用户本机已登录的抖音、小红书、快手、视频号、B站、公众号等自有账号发布；不使用 AiToEarn 账号、OAuth 或 MCP。详见 `core/src/main/resources/skills/self-media/SKILL.md`。

## 新增预置定时任务

首次启动写入一次（用户删掉后不会再加回）：

| 时间 | 提醒文案 |
|---|---|
| 每天 09:00 | 主人，有问题，联系作者解决 |
| 每天 07:00 | 主人，起床了，要上班了 |
| 每天 23:00 | 主人，夜深了，该睡觉了，明天还早起! |

时间是 `Asia/Shanghai` 的当前时区；可以在定时任务页自行修改。

第一条提醒的通知会带作者微信二维码（BigPicture），并有「查看二维码」按钮打开全屏二维码。

## 构建

```powershell
# ACS-6
.\gradlew.bat :app:assembleAcs6 -Pacs6Arm64

# ACS-8（继承 ACS-6 的签名、R8、会员和内置 Key；包名 .a8，应用名 ACS-8）
.\gradlew.bat :app:assembleAcs8 -Pacs8Arm64
```

产物在 app/build/outputs/apk/ 下的构建产物 与 app/build/outputs/apk/ 下的构建产物，均为 arm64 单包，可与 ACS-6 并存。

## ACS-8管理员版（`acs8admin`）

在 ACS-8 基础上生成的管理员自用包：包名 `com.wangzan101.mika.mod.a8admin`，应用名「ACS-8管理员版」，与 ACS-8 同签名、可并存安装。

- 写入 ACS-3 管理员特权：`ADMIN_BYPASS=true`（整包管理员放行）、`ADMIN_CODE_GENERATOR=true` 并内嵌发码私钥。
- 全部权限放开：`HARDENED=false`、`EXPECTED_SIGNER_SHA256` 为空、导出的调试/测试入口打开；`ADMIN_ALL_ACCESS=true` 让功能开关（改自身设置、操作自身界面、读主屏、小窗操作、外部脚本定时任务、主动能力）默认开启，并默认自主执行；用户仍可在设置里关闭。
- 模型预置：`ACS3_MODELS_SEED=true`，首次启动写入 ACS-3 的 AGNES 服务商与全部模型参数（主/看图 `agnes-3.0-flash`、轻量 `agnes-2.5-flash`、生图 `agnes-image-2.5-flash`、生视频 `agnes-video-2.5-flash`），API Key 从本机 `acs3.properties` 注入，无需重新配置。
- 全部技能写入：恢复 ACS-3 的 `construction-scheme`、`fuyuntang-bazi`、`jinbiao-fengshui`、`mark-six-m23`、`mark-six-zodiac`、`sanliao-fengshui`、`xingqi-fengshui` 等技能；普通 `acs6`/`acs8`/`acs9`/`acs10` 通过 `BUILTIN_SKILLS_PRUNED=true` 继续不展示这些技能，ACS-3 与管理员版保留全部技能。

构建：

```powershell
.\gradlew.bat :app:assembleAcs8admin -Pacs8Arm64
```

## 起号助手内置技能（qihao-assistant，2026-12-18）

需求：把 DSH 起号工作台 v0.2.1 的能力改成 ACS-8 内置的「起号助手」技能，完全按 ACS 的使用方式工作。

做法：

- 新增 `core/src/main/resources/skills/qihao-assistant/`：`SKILL.md` 用 ACS 五段式（入口/步骤/容易出错的地方/怎样算办成/什么时候停下交给用户）；原 `qihao-bootstrap`、`qihao-topic-scoring`、`qihao-publish`、`qihao-review` 的内容分别落到 `references/` 下的定位与冷启动、选题打分、内容日历、平台适配与复盘文档。
- 把起号工作台的状态与确定性计算移植为沙箱脚本 `core/src/main/resources/skills/qihao-assistant/scripts/qihao.py`（`core/src/main/resources/skills/qihao-assistant/scripts/manifest.json` 标 `apk:python3`，不联网、无第三方依赖）：状态保存在 `/workspace/起号助手/state.json`，支持 `profile.*`、`plan.*`、`topic.*`、`calendar.*`、`publish.*`、`review.monthly`、`review.status` 与 `rules` 子命令；每个子命令输出 JSON，失败时非 0 退出并在 stderr 给原因，支持 `--json-file` 传长参数。
- ACS 化：不再依赖 DSH 的 qihao 工具、brek/WSL/后台服务；文案和方案由 ACS 主模型写，脚本只做规则、状态、打分与计算。配图/封面用 `acs_draw`，短视频用 `acs_video`；发布用 ACS 本机账号工具：抖音走 `douyin_phone_videos`、`douyin_copy_hints`、`douyin_platform_rules`、`douyin_publish_via_app`、`douyin_verify_publish`、`douyin_publish_log`，小红书、快手、视频号、B站、公众号走各自 `*_publish`、`*_verify_publish`、`*_publish_log` 与 `social_phone_media`，默认 `publish=false` 只预填、用户确认后才 `publish=true`；其他平台用手机/网页工具操作。定时用 `schedule_task`，登录/验证码/风控用 `hand_to_user` 或 `ask_user`。
- 脚本口径与原插件一致：平台规则与简介上限、创作者类型支柱比例、14 天冷启动骨架、选题七维权重与阈值、各平台发布约束、月度复盘五维内部评分与数据质量提示；发布适配的 publisher 字段改为对应的 ACS 工具名，并新增 `publish.metrics` 补录数据。
- 同步修复：`BundledKnowledgeTest` 的技能计数与 `data/` 附件校验（纳入 `laohuangli` 的版式图片）、`BundledScriptsSmokeTest` 补上 `laohuangli` 与 `qihao-assistant` 脚本清单、`laohuangli/scripts/huangli.py` 补 SPDX 与 Usage 头、README 生成段重新生成、提示词/循环/golden 快照随新增内置技能与既有自媒体能力段落更新。

验证：

- `:core:test` 全量通过（含 `BundledKnowledgeTest`、`BundledScriptsManifestTest`、`BundledScriptsSmokeTest`、`ToolNamesInTextTest`、`QihaoAssistantScriptTest`）。
- 构建 `:app:assembleAcs8 -Pacs8Arm64` 与 `:app:assembleAcs8admin -Pacs8Arm64` 通过：
  - app/build/outputs/apk/ 下的构建产物：98,346,240 字节，SHA-256 `28f64edbafc9d8a7c0825ebf26de09303d9eccd487ed41652cb25626772b5a39`
  - app/build/outputs/apk/ 下的构建产物：133,978,125 字节，SHA-256 `e03a123ff09032134c6c0f7f97c802a2e71d1d2a8aab0326c235915c8e9e7c4c`
  - 两个包已复制到桌面的 `ACS-8-3.26-arm64-auto.apk` 与 `ACS-8管理员版-3.26-arm64.apk`。
- 安装：无线调试设备 `192.168.1.2:5555` 上 `adb install -r` 成功，管理员版 `lastUpdateTime=2026-12-18 20:29:59`；安装后核对无障碍服务与通知监听授权仍在，进程与 helper 正常运行。

