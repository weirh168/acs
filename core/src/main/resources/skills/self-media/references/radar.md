# 内容雷达（热点 / RSS / UGC）

把三个 BREEK 的 discovery 技能合并成一个输入层：**热榜提供注意力，RSS 提供事实和深度，UGC 提供受众声音**。三者不是三份互不相关的报告，而是同一条“事件 → 选题 → 内容 Brief → 文章/短视频”流水线。

## 什么时候先用雷达

用户说“今天有什么热点”“有什么值得写的”“看看 RSS/订阅源”“谁提到了我/我的品牌”“帮我找选题”“根据这个热点写一篇公众号/抖音”，或者用户没有给主题、让你自己找选题时，先读本文件，不要直接开始写稿。

用户已经给出明确主题、且事实来自用户材料时，可以跳过雷达，直接进入 `references/workflow.md`。

## 输入

- **账号/赛道**：先看 `/workspace/自媒体账号.md` 有没有平台和账号；没有就按 `references/accounts.md` 问一次，不要连续追问。
- **内容画像**（可选）：`/workspace/内容雷达/profile.json`，没有可复制 `data/profile.example.json`。字段：`niche`、`keywords`、`keyword_aliases`、`platforms`、`audience`、`content_pillars`、`banned_topics`、`weights`。
- **用户指定**：目标平台、体裁（文章/短视频）、时间窗、品牌或竞品关键词。
- **RSS 订阅源**（可选）：`/workspace/内容雷达/feeds.txt`，每行一个 RSS/Atom 地址；参考 `data/feeds.example.txt`。没有就跳过 RSS，不要假装有订阅源。

默认时间窗：热榜看当前，RSS 最近 7 天，UGC 最近 30 天。用户指定时以用户为准。

检索硬预算：一次完整雷达 = **热榜 + RSS + UGC 各查一次**；三类来源都查过算 1 轮，额外补充最多 1 轮。到补充轮无论有没有结果都停止。热榜默认查 `weibo,douyin,zhihu,toutiao,bilibili,baidu`（脚本并发抓取）；预算紧时可只传 `weibo,douyin`。脚本或网页工具超过 60 秒就停止等待。没有可核实原文时，立即换选题、转成不依赖具体数据的方法稿，或请用户给材料——不要继续抓热榜、不要继续搜索，也不要用 `run_command` 或自写脚本抓 Bing/Google。

## 1. 热榜（注意力信号）

优先运行随包脚本（需要用户打开 ACS 的“允许脚本联网”）：

```json
{
  "source": "skills/self-media",
  "script": "scripts/radar_fetch.py",
  "args": ["hot", "--platforms", "weibo,douyin,zhihu,toutiao,bilibili,baidu", "--limit", "10", "--cache-dir", "/workspace/内容雷达/cache", "--cache-ttl", "300", "--stale-ttl", "21600", "--out", "/workspace/内容雷达/hot.json"]
}
```

平台代码：`weibo`、`douyin`、`zhihu`、`toutiao`、`bilibili`、`baidu`、`rednote`。脚本会先查 60s 公益接口，失败再试 xxapi；都失败时在 JSON 的 `errors` 里如实记录。

脚本会并发抓取多个平台；`heat` 缺失时返回 `null`（不要当成热度 0）。xxapi 的抖音/微博条目如果没有 `url`，脚本会生成对应平台的搜索链接，避免出现空白链接。

热榜默认每个平台保留 10 条（`--limit 10`），避免六个平台的完整 JSON 超出工具输出上限；需要更多时显式传 `--limit`，并优先用 `read_file` 分段读取，不能凭被截断的内容报数。

缓存：成功抓取的平台会在 `--cache-dir` 下缓存 5 分钟（`--cache-ttl` 可调）；失败源会缓存 60 秒（`--failure-cache-ttl` 可调），避免在 429/SSL 超时后反复重试；错误仍会写入 `errors`。不要为了刷新缓存把 TTL 设为 0 后反复调用。

抗限流：429、5xx、超时、SSL 握手失败会自动重试一次（约 0.5–3 秒退避，429 优先按 `Retry-After`）；同一域名最多 2 个并发请求。全部接口都失败时，会使用最近 6 小时内最后一次成功的缓存（`--stale-ttl`），把条目标记 `stale=true` 并在 `errors` 里写明“using stale cache”。报告必须把 `stale` 数量单独说明，不能当成实时数据。

`hot`/`rss` 的 JSON 顶层有 `summary`：`items`、`by_source`、`by_platform`、`with_url`、`with_heat`、`stale`、`errors`。**报告里的条数、平台数、失败源数必须直接引用 `summary`，不能自己估算或改写。** `source` 字段为 `hot` 的就是热榜，为 `rss` 的就是订阅，为 `ugc` 的才是 UGC；不要把热榜说成 UGC，也不要把 RSS 条数说成热榜条数。没有 `summary` 或读不到时，先如实写“未能统计”，不要编造数字。`stale` 大于 0 时，报告要注明“含 N 条过期缓存”，不要把过期数据当实时热点。

**如果网络/脚本联网关闭：**

1. 用 `web_navigate` 打开 `https://60s.viki.moe/v2/weibo` 等接口（或 `https://v2.xxapi.cn/api/...`），用 `web_read_page`/`web_capture` 读 JSON；
2. 把规范化后的条目写入 `/workspace/内容雷达/hot.json`，字段见下面的统一条目格式；
3. 或改用 `web_search` 搜索“今日热搜 + 赛道”，但要在结果里注明来源和覆盖限制。

热榜只当**注意力信号**，不是事实来源；标题本身不构成可发布的结论。

## 2. RSS（用户自选订阅源）

```json
{
  "source": "skills/self-media",
  "script": "scripts/radar_fetch.py",
  "args": ["rss", "--feeds", "/workspace/内容雷达/feeds.txt", "--ai", "--keyword", "AI,智能体,自媒体", "--since", "7", "--out", "/workspace/内容雷达/rss.json"]
}
```

- `--url` 可重复，直接指定单个源；`--feeds` 是每行一个 URL 的清单。
- `--keyword` 是逗号分隔的标题/摘要关键词；`--since` 是天数；`--limit` 默认 30。
- `--ai` 会额外读取随包 AI 订阅示例 `data/ai-feeds.example.txt`（量子位、OpenAI、Google AI、DeepMind、The Verge AI、Ars Technica AI、MIT Technology Review AI、Wired AI）；你也可以用自己的 feeds。
- 脚本用 Python 标准库解析 RSS 2.0/Atom，按关键词和时间过滤、去重、排序；只输出标题、来源、日期、摘要片段和链接，不抓全文。
- 没有 `pubDate` 的条目不因时间窗被误删，排在有日期的条目之后。
- 某个源失败时跳过并在 `errors` 中列出，不中断其他源。
- 没有 RSS 源时不要伪造；可以问用户要订阅地址，或用 `web_search` 搜同主题的文章作为补充，但要标记为“搜索补充”。

## 3. UGC（受众声音）

UGC 不走脚本；用 ACS 的 `web_search` 搜索、`web_read_page` 读正文。输入至少要有品牌名/账号名或竞品名；没有就问用户一次。

三条路径（来自 BREEK `skill-ugc-discovery`）：

1. **平台搜索**：`"{品牌/账号} 测评"`、`"{品牌/账号} 推荐"`、`"{品牌/账号} site:xiaohongshu.com"`、`"{品牌/账号} 好物"`。
2. **话题/标签**：`"#{品牌/账号}# site:weibo.com"`、`"{品牌/账号} 话题"`、`"{品牌/账号} 标签"`。
3. **社区讨论**：`"{品牌} 怎么样"`、`"{品牌} 值得买吗"`、`"{品牌} 吐槽"`、`"{品牌} 避坑"`。

按 `content_type` 调整侧重：`reviews` 侧重测评/推荐，`complaints` 侧重吐槽/避坑，`all` 均衡搜索。

如果 B站搜索返回 412、抖音无公开结果等，改用 `web_search` 的 `site:bilibili.com`、`site:zhihu.com`、`site:xiaohongshu.com` 备用查询，或换一个平台；不要反复请求同一失败接口。每条仍必须带来源链接。

对每条候选：

- 用 `web_read_page` 读来源正文，不只依赖搜索摘要；
- 记录平台、标题、链接、日期、摘要、估算互动量（如果页面有）、情感（正面/中性/负面）；
- **每条 UGC 必须附来源链接**；没有链接的不要写进结果；
- UGC 是受众反应，不是事实。不要因为一条吐槽就断言产品有问题；也不要把 UGC 原文整段搬走。
- 负面反馈单独列出，用“事实 + 可核实来源 + 建设性回应”的语气，不做人身攻击。

把结果写成 `/workspace/内容雷达/ugc.json`，每个元素采用统一条目格式（见下）。

## 统一条目格式

`radar_fetch.py` 输出和 UGC 手工文件都使用这个结构；`radar_fuse.py` 会合并它。

```json
{
  "source": "hot | rss | ugc",
  "platform": "微博 / 抖音 / 小红书 / 网站名",
  "title": "条目标题",
  "url": "https://...",
  "published_at": "2026-12-19T10:00:00+00:00",
  "summary": "摘要；RSS 保留来源摘要，UGC 只记录短摘要",
  "heat": 12345,
  "keywords": ["AI", "智能体"],
  "sentiment": "positive | neutral | negative",
  "evidence_level": "signal | source | audience"
}
```

`heat` 只在 hot 条目里有；`sentiment` 主要用于 UGC；RSS 的 `evidence_level` 为 `source`。

## 4. 融合与选题评分

把 hot/rss/ugc 合并，先聚类再评分。优先用随包脚本（纯离线，不需要联网）：

```json
{
  "source": "skills/self-media",
  "script": "scripts/radar_fuse.py",
  "args": ["--items", "/workspace/内容雷达/hot.json", "/workspace/内容雷达/rss.json", "/workspace/内容雷达/ugc.json", "--profile", "/workspace/内容雷达/profile.json", "--top", "5", "--out", "/workspace/内容雷达/topics.md"]
}
```

脚本会：

1. 按标题相似度和关键词把同一事件的条目合并成一个 `StoryCluster`；
2. 把各平台热度换算成百分位，按 `data/profile.example.json` 的权重计算：
   - 热度 25%、赛道匹配 25%、权威/深度 20%、受众共鸣 20%、可制作性 10%；
3. `keywords` 会按 `keyword_aliases` 和内置的常见别名扩展（例如 AI → Claude、GPT、大模型、智能体）；语义相关但字面不含关键词的条目也能参与赛道匹配；
4. 对缺少原文来源、只有单一来源、含“网传/爆料”、触及 `banned_topics` 的选题扣分并标注风险；
5. 输出 3–5 个选题卡（默认 5 个）。

如果 `radar_fuse.py` 不可用，就按同一套规则手工聚类和评分；不要跳过“同一事件去重”。

### 三种信号的组合怎么用

| 组合 | 判断 |
|---|---|
| 热榜 + RSS + UGC | 优先候选；热度、事实、受众都有，适合做重点文章或视频 |
| 热榜 + RSS | 事件型选题，适合快讯 + 解读；需要补受众反馈 |
| RSS + UGC（无热榜） | 长尾/避坑/测评型选题，适合深度文章，短视频要重新找钩子 |
| 只有热榜 | 先核实；没有原文来源时只标记为“热点信号”，不能直接写事实性结论 |
| 只有 UGC | 受众洞察或回应素材；不是新闻事实，除非另有权威来源 |

### 选题卡交付格式

```markdown
# 内容雷达｜日期

## 候选选题
### 1. {一句话事件}（{score} 分）
- 来源：热榜×N、RSS×N、UGC×N
- 平台：微博、抖音、小红书
- 为什么现在写：{时间/热度/讨论点}
- 建议角度：{文章角度} / {短视频角度}
- 证据链接：{2–3 条原文}
- 风险：{待核实/版权/情绪/合规}
```

给 3–5 个候选，最后推荐 1 个，并说明推荐理由。用户选定后（或用户授权你选）再做 ContentBrief。

## 5. 从选题到 ContentBrief

选定一个选题后，读 `references/content-brief.md`，把事实、来源、UGC 引语、反方观点、文章主线和短视频钩子写进 `/workspace/内容草稿/content-brief.md`。**没有 Brief 不要直接写长文章或长视频脚本**，否则容易写成热点评论或素材拼贴。

写文章前还要读 `references/fact-check.md`：没有链接的年份、百分比、平台政策、公司动作和案例都不是事实，不能写进正文。

随后按 `references/workflow.md` 写文章/短视频；文章和视频必须用同一份 Brief 的事实，不能一边说 A 一边说 B。

## 6. 纪律

- 热榜是注意力，RSS 是来源，UGC 是受众反应；三者的证据等级不能混用。
- 每条事实至少要有可核实的原文链接；只有热榜标题时，明确写“待核实”。
- UGC 不整段搬运，不伪造链接、互动量或情感判断。
- 不使用未列出的第三方热榜接口，不直接抓平台官网反爬页面。
- 不伪造 RSS 结果、热度或发布时间；没有就说明没有。
- 不用 `run_command` 抓搜索引擎；不要为了找来源连续检索十几轮。
- 不写未成年人、医疗/金融承诺、夸大疗效或收益的内容。
- 文章/短视频发布前仍按 `references/workflow.md` 做用户确认；内容雷达不自动发布。
