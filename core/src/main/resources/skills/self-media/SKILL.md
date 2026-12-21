---
name: self-media
display: 自媒体运营
description: 用ACS模型做自媒体：热点/RSS/UGC选题、图文视频创作与发布
aliases: ["自媒体运营", "内容运营", "全域内容运营", "一键分发", "多平台发布", "涨粉", "带货变现", "发小红书", "发抖音", "写文案", "做短视频", "内容雷达", "选题雷达", "热点选题", "热搜选题", "RSS选题", "UGC选题", "今日头条模板", "头条模板", "爆款模板", "头条爆款", "自媒体工作流", "Workflow Skill", "内容工作流"]
apps: ["douyin", "xiaohongshu", "bilibili", "kuaishou", "baijiahao", "toutiao", "zhihu", "weibo", "wechat"]
sites: ["douyin.com", "xiaohongshu.com", "bilibili.com", "zhihu.com", "weibo.com", "youtube.com", "instagram.com"]
terms: ["自媒体", "运营", "涨粉", "变现", "内容", "文案", "图片", "配图", "封面", "短视频", "视频", "配音", "字幕", "发布", "分发", "多平台", "矩阵", "账号", "小红书", "抖音", "快手", "视频号", "B站", "公众号", "头条", "今日头条", "TikTok", "热点", "热搜", "选题", "雷达", "RSS", "UGC", "订阅", "口碑", "测评", "爆款", "模板", "工作流", "Workflow", "验收", "复核"]
---
## 入口

用户要写自媒体文案、做图文、生成配图或封面、做短视频、把内容发到自己的抖音、小红书、快手、视频号、B站、公众号等账号、做账号矩阵或内容复盘时用本技能。

- **创作直接用 ACS 配置的模型**：你当前运行的主模型负责选题、文案、标题、话题、脚本和发布说明；配图、封面用 `acs_draw`，短视频用 `acs_video`（它们分别调用 ACS 设置里配置的「生图模型」「生视频模型」）。不要登录或调用任何 AiToEarn 账号，也不要索要第三方 API Key。
- **账号用自己的**：只操作用户本机已登录的自媒体 App 或网页账号；首次使用按 `references/accounts.md` 和用户确认平台与账号并记到本地台账。
- **先发现再创作**：用户问“今天有什么热点/值得写什么/看看 RSS/UGC/找选题”时，先读 `references/radar.md`，用内容雷达给出 3–5 个选题卡，选定后再写文章或短视频。用户直接指定主题时跳过雷达。
- **只借鉴好功能**：多平台差异化改写、发布前确认、发布后核实、矩阵排期、AI 内容标识、未成年人安全等纪律照做，细节见 references。
- **今日头条先选模板**：写今日头条时，先读 `references/toutiao-templates.md`，按热点类型选 A–E 模板；标题 20–30 字，正文 3–6 个小节，结尾留问题。模板只给结构，事实仍要核查。
- **完整文章走 Workflow Skill**：从雷达开始做一篇完整文章时，先读 `references/workflow-skill.md`，用 `scripts/workflow.py` 固定跑「雷达 → Brief → 事实表 → 文章 → article_check.py → 独立复核 → 发布确认」。每一步必须 `check` 通过，不能跳步。

## 内容雷达（热点 / RSS / UGC）

内容雷达是发现层，不替代创作和发布：

- **热榜**：微博/抖音/知乎/头条/B站等实时注意力信号；只当信号，不当事实。
- **RSS**：用户自选订阅源的深度更新；用于事实、时间线和原文。
- **UGC**：品牌/账号/竞品的测评、口碑、吐槽；用于受众痛点，不当事实来源。

脚本随技能提供：

- `scripts/radar_fetch.py`：抓热榜（`hot`）或解析 RSS/Atom（`rss`），需要用户在 ACS 设置里允许脚本联网。
- `scripts/radar_fuse.py`：离线聚类、去重、评分，输出选题卡。

没有用户订阅源时，RSS 可传 `--ai` 使用随包 AI 源（量子位、OpenAI、Google AI、DeepMind、The Verge AI、Ars Technica AI、MIT Technology Review AI、Wired AI）；热榜可传 `--cache-dir` 复用 5 分钟内的成功结果，失败源缓存 60 秒；429/5xx/超时/SSL 会自动退避重试，全部失败时可用 6 小时内的最后成功缓存（`stale=true`，必须标注）。

报告里的数量必须引用 `hot`/`rss` JSON 顶层的 `summary`；`source=hot`、`source=rss`、`source=ugc` 三类不能混称，不能把热榜说成 UGC。

没有网络或未允许脚本联网时，按 `references/radar.md` 的替代路径用 `web_search`/`web_navigate`/`web_read_page` 收集并写成同格式 JSON；不要伪造数据。

## Workflow Skill（自媒体试点）

完整文章用 `scripts/workflow.py` 跑固定链路，产物放在 `/workspace/内容草稿/workflows/<run>/`：

- `start`：创建 run 和验收状态
- 每步写产物后运行 `check --step ...`；`article_check.py` 由脚本自动执行
- 独立复核：`review-request` 生成请求，交给 `spawn_agent` 只读复核，`record-review` 写回，再 `check review`
- 发布前：用户明确确认后 `confirm`；`check publish_confirmation`
- 收尾：`finish`；`draft` 生成未启用的 Skill 草稿，用户确认后才 `skill_save`

完整参数、产物和验收表见 `references/workflow-skill.md`。Workflow 只做顺序和验收，不替代事实核查，也不自动发布。

## 文章事实与交付自检（强制）

写作前读 `references/fact-check.md`，先建事实表；没有来源的年份、百分比、政策、公司动作、案例，不写进正文。

- 事实/数据型文章：核心事实至少 2 个可点击来源；找不到就换选题或标“待核实”，不要编造。
- 搜索只用 `web_search`/`web_navigate`/`web_read_page`；一次完整雷达 = 热榜 + RSS + UGC 各一次，额外补充最多 1 轮，超过 60 秒就停。热榜默认并发查 `weibo,douyin,zhihu,toutiao,bilibili,baidu`（可用 `--cache-dir` 缓存成功平台 5 分钟），预算紧可只查微博/抖音；禁止用 `run_command` 自己抓 Bing/Google。没有来源就转方法稿或换题，不要无限检索。
- 长文写到 `/workspace/内容草稿/`，然后运行 `scripts/article_check.py`；`ok=false` 必须改完再重跑。
- 交付时附文件路径；需要时用 `share_file`。不要把只在聊天里出现的文章当成已保存。

## 步骤

0. **选题（按需）**：用户来找热点/选题时，先按 `references/radar.md` 做内容雷达，交付 3–5 个带来源和风险的选题卡，推荐 1 个；用户选定后进入下面步骤。用户已经给出主题或素材时跳过。
1. **确认账号与目标**：先读 `/workspace/自媒体账号.md`（没有就按 `references/accounts.md` 让用户报平台和昵称，记下来，不要记密码或验证码）。确认要发的平台、账号、时间；用户没说就按内容选 1–2 个最合适的平台先做，不要连续追问可自动决定的细节。
2. **用 ACS 模型出稿**：按 `references/workflow.md` 做提纲、正文或脚本；完整文章先按 `references/workflow-skill.md` 启动 workflow，按阶段把产物写入 `/workspace/内容草稿/workflows/<run>/` 并用 `workflow.py check` 验收。有选题时先按 `references/content-brief.md` 写 Brief，文章和短视频共用同一份事实。长稿用 `write_file` 写到 run 目录；标题、正文、话题、封面文案和平台化改写都在回复里写好。
3. **生成媒体**：需要图片或封面时调用 `acs_draw`（一次一张，多张就多次调用），需要短视频调用 `acs_video`。提示词按 `references/media.md` 写；如果 ACS 没配置生图或生视频模型，直接告诉用户去「设置 → AI 引擎」配置，不要假装生成或用外部账号。
4. **平台适配**：按 `references/platforms.md` 逐平台改标题、正文、话题、画面比例；一稿多平台不要原样复制。
5. **发布前确认**：把平台、账号、标题、正文、媒体文件和发布时间列给用户确认；用户明确同意后才执行发布。
6. **发布到自己的账号**：
   - 抖音（手机端不必连电脑）：先 `douyin_phone_videos` 选视频（不打开相册猜路径），`douyin_copy_hints(path)` 读账号定位和抖音真实推荐话题；写 3 个标题候选和 3-5 个话题，用户确认后用 `douyin_publish_via_app(path, title, publish=false)` 只填好停在发布页，用户再确认后传 `publish=true`；发布后用 `douyin_verify_publish(title)` 和 `douyin_publish_log` 核对并留痕。`douyin_status`、`douyin_profile`、`douyin_works`、`douyin_comments`、`douyin_phone_publish_plan/confirm`、`douyin_publish_plan/confirm` 依赖电脑桥或已下线的官方接口；工具不存在或报未连接时不要硬调，改用抖音 App 手动发布。互动类工具 `douyin_comments_read`、`douyin_comments_ledger`、`douyin_watch`、`douyin_like`、`douyin_comment` 可用，但点赞/评论只对关注名单生效，且必须在用户明确确认后执行。图文、多图或工具不可用时，按 `references/platforms.md` 用手机工具操作抖音 App。
   - 小红书、快手、视频号、B站、公众号：优先用专用工具 `xiaohongshu_publish`、`kuaishou_publish`、`shipinhao_publish`、`bilibili_publish`、`gongzhonghao_publish`。参数 `title`、`body`、`media`，默认 `publish=false` 只打开平台发布页并尽量预填；用户确认后传 `publish=true`。先用 `social_phone_media` 查手机里的图片/视频路径，不要把相册猜成文件路径。发布后用对应平台的 `*_verify_publish(title)` 和 `*_publish_log` 核对；发布前必须按第 5 步确认。
   - 专用工具会按平台能力尝试：小红书/快手用系统分享打开发布页并填标题正文；B站/视频号按 App 文字入口进入投稿/发表页；公众号打开 Mika 内置浏览器后台并把标题正文放入剪贴板。遇到相册选择器、登录/验证码、风控或页面改版停在半路时，照实报告卡点，再用 `phone_launch_app`/`phone_observe`/`phone_tap`/`web_*` 继续或交给用户；不要反复点发布。
   - 百家号、今日头条、知乎、微博：暂无专用发布工具，用 `phone_launch_app` 打开对应 App，`phone_observe` 看屏，`phone_tap`、`phone_type_text` 逐步操作发布；需要登录时用 `hand_to_user` 让用户自己登录，绝不索要密码或验证码。
   - 公众号网页后台仍可用 `web_navigate` 打开 `https://mp.weixin.qq.com/`，用 `web_read_page`、`web_upload` 和网页点击输入工具操作；未登录同样交给用户。
   - 需要定时：用 `schedule_task` 创建到点执行的任务，告诉用户到时手机要可用且账号保持登录。
7. **发布后核实**：回到作品页、主页或发布记录确认作品可见、标题正文媒体正确；抖音可用 douyin_verify_publish、douyin_publish_log；其他平台用 `phone_observe` 或 `web_read_page` 检查，别把「点了发布」当成功。失败时先看页面和原因再决定，不盲目重试。

## 容易出错的地方

- 只用 ACS 已配置的模型与用户本机账号；不要出现 AiToEarn、MCP、OAuth 授权链接、积分、任务广场、DramaBox 等第三方管理账号流程。
- 生成图片、视频后不要编造 URL；`acs_draw`、`acs_video` 的结果是存到手机相册（和工作区）的文件，发布时从相册选或按工具返回的路径处理。
- 平台字数、话题数量、画面比例、AI 标识以 App 或网页当前实际界面为准，不凭记忆承诺；不确定时先看界面说明。
- 发布、修改、删除、评论、关注等写操作必须经过用户确认；用户没明确说「发」就不要按发布按钮。
- 多账号时先确认当前登录的是目标账号（看头像、昵称或「我」页），别发错号。
- 不生成涉及未成年人（18 岁以下）的内容；儿童用品只描述产品本身。
- 不编造数据、销量、资质或用户评价；引用网络信息时用 `web_read_page` 读原文并写来源。
- **事实红线**：年份、百分比、平台政策、公司发布、用户数、案例必须有可点击来源；没有链接就删除或改定性表述，不能写“据公开数据”“据官方”。真实案例要有来源，否则只能写“示例/假设场景”。
- **Workflow 红线**：不能跳过 `workflow.py check`；`article_check.py` 失败必须修改重跑；复核 fail 必须用 `workflow.py reopen` 退回上游，不能改 `review.json` 冒充通过；独立复核必须真实调用 `spawn_agent` 并拿到 UUID 的 `childRunId`，作者不能自审；工具不可用就停下，不能伪造 `review.json`；发布确认必须记录用户原话。
- **搜索红线**：不要用 `run_command` 或自写脚本抓 Bing/Google；用 ACS 的网页工具，最多 2 轮。找不到来源就换选题或如实标“待核实”，不要耗在检索上。
- **交付红线**：长文必须保存到 `/workspace/内容草稿/` 并通过 `scripts/article_check.py`；事实型文章要有至少 2 个来源，否则不算完成。
- 定时任务只是到点执行，不保证平台一定发布成功；到点后仍要按步骤核实。
- 本技能自带 `scripts/radar_fetch.py` 和 `scripts/radar_fuse.py`；用 `run_bundled_script` 时 `source` 填 `skills/self-media`。联网脚本需要在 ACS 设置里打开“允许脚本联网”；关闭时按 `references/radar.md` 用 ACS 网页工具替代，不要承诺脚本已跑通。配图/视频用 `acs_draw`/`acs_video`，文件处理用 `run_command`/`write_file`。

## 怎样算办成(核实证据)

发现类：给出 3–5 个带来源、评分和风险的选题卡，并推荐 1 个；没有来源或热度时如实说明；选定后产出 ContentBrief。创作类：完整文章已走 `workflow.py` 固定链路，全部必需步骤 `check` 通过，`article_check.py` 通过，独立复核 pass，长文已保存到 run 目录；事实型文章至少有 2 个可点击来源；图片或视频文件已实际生成并可交付。发布类：用户确认后才记录/发布，并在指定账号的作品列表或后台看到已发布的标题和内容，或如实说明卡在登录、审核、配置。定时类：`schedule_task` 返回创建成功并给出启动时间与触发内容，并提醒到期后核实。没有完成时明确说缺少什么。

## 什么时候停下交给用户

- 首次登录任何平台、出现验证码、风控、实名、手机验证，或需要切换、添加账号时，用 `hand_to_user` 或 `ask_user` 交给用户。
- 发布、删除、修改已发布作品、评论、私信、付费推广、开通服务等写操作需要用户确认。
- 需要配置 ACS 生图或生视频模型而当前未配置时，提示用户到「设置 → AI 引擎」配置后再继续。
- 多账号或多平台目标不明确，或平台限制与用户要求冲突（如要求超过平台字数限制）时先问用户。
