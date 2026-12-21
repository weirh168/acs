---
name: qihao-assistant
display: 起号助手
description: 账号定位、起号方案、选题打分、内容日历、多平台适配与月度复盘
aliases: ["起号助手", "起号工作台", "起号", "养号", "新账号", "账号定位", "起号方案", "起号计划", "选题打分", "选题评分", "内容日历", "排期", "一稿多发", "多平台发布", "发布适配", "月度复盘", "内容复盘", "月报"]
apps: ["douyin", "xiaohongshu", "wechat", "bilibili", "kuaishou", "zhihu", "weibo", "toutiao", "baijiahao"]
sites: ["douyin.com", "xiaohongshu.com", "zhihu.com", "weibo.com", "bilibili.com"]
terms: ["起号", "起号助手", "起号工作台", "账号", "定位", "昵称", "简介", "赛道", "人设", "受众", "选题", "打分", "内容日历", "排期", "支柱", "发布", "适配", "一稿多发", "多平台", "复盘", "月报", "涨粉", "抖音", "小红书", "视频号", "快手", "B站", "公众号", "知乎", "头条"]
---
## 入口

用户说「起号」「起号助手」「帮我做个起号方案」「账号定位」「昵称/简介怎么写」「这个选题值不值得做」「排一下内容日历」「一稿多发怎么改」「做个月度复盘」时用本技能。

本技能把起号工作台的账本、规则和校验搬进 ACS：**你（ACS 主模型）负责写方案和文案，脚本负责状态、规则、打分和计算**。

- 状态与计算：用 `run_bundled_script` 运行 `scripts/qihao.py`，`source` 填 `skills/qihao-assistant`；状态存在 `/workspace/起号助手/state.json`。子命令输出 JSON，失败时退出码非 0、stderr 有一句原因。
- 细节按需用 `skill_read` 读取本技能的 `references/bootstrap.md`、`references/scoring.md`、`references/calendar.md`、`references/publish.md`、`references/review.md`。
- 不需要电脑：不用 DSH 的 `qihao_*` 工具，不用 brek/WSL/AiToEarn/OAuth/MCP，不登录第三方管理账号。
- 配图/封面用 `acs_draw`，短视频用 `acs_video`（ACS 设置里配置的生图/生视频模型）。
- 发布用 ACS 本机的平台工具或手机/网页操作，**必须先让用户确认**；本技能负责方案、适配核对和台账，不自动发布。

## 步骤

1. **看状态、定范围**：先运行 `profile.list`（或 `profile.show`）看当前账号；用户只问其中一步就只做那一步，不要强行走完全程。首次使用按第 2 步建档。脚本调用格式（`args` 里每个元素原样传入，JSON 作为一个字符串参数）：

   ```text
   run_bundled_script(source="skills/qihao-assistant", script="scripts/qihao.py", args=["profile.list", "--json", "{}"])
   ```

   可用子命令：`rules`、`profile.list/show/create/update/select/remove`、`plan.outline/save/show`、`topic.list/add/update/score/remove`、`calendar.list/generate/add/update/remove`、`publish.list/add/update/adapt/ship/metrics/remove`、`review.monthly/status`。
2. **账号档案**：首次问清平台、赛道、人设、目标人群、内容形式、更新频率（用户没说的先按默认，不要连续追问）。`profile.create` 传 `name`（内部标识）和 `platform`（`douyin`/`xiaohongshu`/`shipinhao`/`bilibili`/`kuaishou`/`toutiao`/`gongzhonghao`），其余 `niche`/`persona`/`audience`/`form`/`cadence`/`stage`（starting/growing/mature）/`creatorType`（ip/goods/food/fashion/career）。新建或更新会把该账号设为当前。
3. **起号方案**：`plan.outline` 返回平台规则、创作者类型的内容支柱比例、撰写要求和 14 天冷启动骨架（可传 `days` 3-60、`startDate`）。按返回的 `requirements` 你亲自写 3 个昵称候选、A/B 两版简介和逐条标题；用 `plan.save` 保存（字段 `nicknames`/`bioA`/`bioB`/`calendar`），脚本按平台字数上限硬裁剪并返回 `warnings`，**告警要如实转给用户**。`plan.show` 看已存方案。定位与冷启动打法见 `references/bootstrap.md`，排期规则见 `references/calendar.md`。
4. **选题打分**：`topic.add` 或 `topic.update` 写标题、角度（`angle`）、来源；打分用 `topic.score` 传七个维度 1-10：`flow`(流量) `fit`(匹配) `diff`(差异化) `monetize`(变现) `evergreen`(时效/常青) `cost`(制作成本，反向：越高越省钱) `risk`(合规风险，反向：越高越安全)。脚本按固定权重算出 `score` 和 `verdict`，不要自己心算；≥70 做、50-69 改方向、<50 不做。口径和标尺见 `references/scoring.md`。
5. **内容日历**：`calendar.generate` 按平台阶段频率和内容支柱比例生成排期（会覆盖该账号现有日历，先确认），或 `calendar.add`/`update`/`remove` 增改。高分选题优先排期，把选题状态改为 `planned`；发布后改 `done`。
6. **发布适配**：`publish.add` 建条目（标题、正文、标签、`mediaType`、目标平台 `platforms`、`scheduledAt`）；`publish.adapt` 返回各平台标题字数、标签数、类型、画面比例、对应 ACS 发布工具和 `warnings`；按 `warnings` 逐条消除并**按平台改写法**，不是简单截断。平台约束与发布入口见 `references/publish.md`。
7. **发布与核实（只碰用户自己的账号）**：只有用户明确要发布时才做。
   - 先确定目标平台和手机媒体：`social_phone_media`（图片/视频路径）或 `douyin_phone_videos`；
   - 把平台、账号、标题、正文、话题、媒体、时间列给用户确认（用 `ask_user` 或等用户明确答复）；未确认不得点发布；
   - 抖音：先 `douyin_platform_rules`、`douyin_copy_hints`，再 `douyin_publish_via_app(path, title, publish=false)` 只预填，确认后传 `publish=true`；发布后用 `douyin_verify_publish` 和 `douyin_publish_log` 核对；
   - 小红书/快手/视频号/B站/公众号：用各自专用工具 `xiaohongshu_publish` / `kuaishou_publish` / `shipinhao_publish` / `bilibili_publish` / `gongzhonghao_publish`（默认 `publish=false` 只打开并尽量预填，确认后 `publish=true`），发布后用对应的 `*_verify_publish`、`*_publish_log` 核对；
   - 头条/知乎/微博等无专用发布工具：用 `phone_launch_app` 打开 App，`phone_observe` 看屏后逐步操作；网页后台用 `web_navigate`、`web_read_page`、`web_upload`；每步看当前界面，不按记忆点坐标；
   - 发布成功后在脚本里 `publish.ship` 标记（`id`、`publishedAt`、`platform`、可选 `metrics`）；失败或核对不了不要标成 shipped，不要重复发，照实说卡在哪里。
8. **月度复盘**：从平台数据中心/创作中心读到数据后，用 `publish.metrics` 给对应发布项补 `views`/`likes`/`comments`/`shares`/`saves`；再用 `review.monthly` 传 `month`（YYYY-MM，默认上月）、可选 `platform`/`followers`/`followersChange`/`plannedPosts`/`benchmark`。脚本算互动率、Top3、支柱/格式表现、环比、内部评分和数据质量提示；你按返回的 `markdown` 结构写 3-5 条下月建议（做什么/数据依据/如何落地），不要手算或改脚本给的数值。口径见 `references/review.md`。
9. **交付**：方案、报告用 `write_file` 写到 `/workspace/起号助手/` 或 `/workspace/内容草稿/`；需要文件时用 `share_file`。定时发布用 `schedule_task` 创建到点任务，并提醒用户到点手机需可用且已登录。

## 容易出错的地方

- **不要调用 DSH 的 qihao_profile、qihao_plan 等旧工具**：这里没有那些工具，全部走 `run_bundled_script` 的 `scripts/qihao.py`；也不要提 brek、WSL、AiToEarn、OAuth、MCP。
- **没有沙箱时**：`run_bundled_script` 不可用或脚本报错时，不要假装已保存/已计算；把方案直接写在回复里并说明状态暂未保存。
- **不要编造平台规则**：字数、标签数、比例、入口以 `publish.adapt` 和平台当前界面为准；`warnings` 为空只代表没越界，不代表内容合格。
- **发布是三段闸**：适配 ≠ 合规 ≠ 用户同意。写操作（发布、修改、删除、评论、关注、私信）必须经用户明确确认；`publish=false` 不算发布。多账号先确认当前登录的是目标账号；登录/验证码/风控/实名用 `hand_to_user` 或 `ask_user`，不索要密码/验证码。
- **一稿多发要改讲法**：同一条内容别原样连发多平台；同一天多平台发布建议间隔 2 小时以上；付费推广单独标注。
- **红线**：站外导流（微信/手机号/加V）会被拦下告警；不要写绝对化承诺；真实案例脱敏（项目名/图纸/金额）；纯 AI 画面按平台要求标 AIGC；不生成未成年人（18 岁以下）内容。
- **账号取舍**：粉丝量不是保号理由；跨赛道/有违规记录/纯个人无绑定资产时重新起号；旧作品设私密不要批量删除；设备别频繁切号。
- **数据不造假**：复盘只读用户 App/后台实际显示的数据；数据覆盖低于 50% 或少于 5 条时要先说明，不能把缺数据当没效果；样本不足的告警要原样转达。
- 用户只问「值不值得做」「怎么改简介」时，不需要走完整个流程，也不要求登录或联网。

## 怎样算办成(核实证据)

- 建档/方案：`plan.save` 返回 `ok` 和 `warnings`，昵称、A/B 简介、日历已写入脚本状态；告警已转述。
- 选题：`topic.score` 返回七维分数、综合分和结论；排序建议与脚本结果一致。
- 日历：`calendar.list` 能看到排期（日期/支柱/形式/标题/状态）。
- 发布适配：`publish.adapt` 返回每个目标平台的约束与 `warnings`，每条都有处理结果。
- 发布：用户确认后，在目标平台看到已发布作品（`douyin_verify_publish`、对应平台的 `*_verify_publish` 或作品列表），并已 `publish.ship` 记录；没成则如实说明停在哪一步、缺什么。
- 复盘：`review.monthly` 返回报告与数据质量提示；下月建议每条有数据依据和落地动作；报告文件写出后路径正确。
- 没有办成时调用 `end_not_done` 或在回复中明确说哪部分没做到及原因。

## 什么时候停下交给用户

- 需要用户选择：平台/账号/赛道/人设等关键信息缺失、多账号选哪个、发布时间或预算、多个方案取舍时，用 `ask_user`。
- 需要用户亲自操作：登录、验证码、实名、风控提示、系统权限、相册选择器卡住、页面改版导致找不到入口时，用 `hand_to_user` 或 `ask_user`；不绕过、不重复点发布。
- 发布、删除或修改已发布内容、评论、关注、私信、付费推广等写操作前必须确认；用户没确认就停在预填/适配阶段。
- 用户要发布但没有配置生图/生视频模型时，提示去「设置 → AI 引擎」配置，不假装生成。
- 平台限制与用户要求冲突（超过字数/标签数、要求保证过审等）或涉及敏感赛道/未成年人时，说明并请用户决定。
