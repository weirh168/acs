# 一稿多发：适配，不是粘贴

先记住一句：**平台适配的核心不是改字数，是改讲法。** 字数超了改字数，讲法不对改了也白发。

## 适配工具怎么用

- `publish.add` 建条目：标题、正文/口播稿、标签、内容类型（video / image / article / answer）、目标平台、计划时间。
- `publish.adapt` 出各平台差异：标题上限、标签上限、类型是否支持、推荐画面比例、对应的 ACS 发布工具和 warnings。
- `publish.ship` 只标记台账，**不发布**；真正发布用 ACS 的平台工具，并且要用户确认。

## 各平台硬约束（改之前先对一遍）

| 平台 | 平台 id | 标题上限 | 标签 | 支持类型 | 画面 | ACS 发布工具 |
|---|---|---|---|---|---|---|
| 小红书 | xiaohongshu | 20 字 | ≤10 | image / video | 3:4 或 1:1，视频竖版 | xiaohongshu_publish |
| 抖音 | douyin | 30 字（脚本硬限） | ≤5 | video / image | 9:16 | douyin_publish_via_app |
| 视频号 | shipinhao | 22 字 | ≤5 | video | 9:16 | shipinhao_publish |
| B站 | bilibili | 80 字 | ≤10 | video | 16:9 为主，分区+标签必填 | bilibili_publish |
| 快手 | kuaishou | 500 字 | ≤5 | video / image | 9:16 | kuaishou_publish |
| 公众号 | gongzhonghao | 64 字 | 0 | article | 首图 2.35:1 | gongzhonghao_publish |
| 知乎 | zhihu | 100 字 | ≤5 | article / answer | 无 | 手机或网页工具手动发布 |

平台界面会更新，实际字数、话题数、比例限制以 App 或网页当前界面为准。

## 适配四步

1. **先看 `adapt` 的 warnings**，逐条消掉。warnings 为空不代表能发，只代表没越界。
2. **改标题**：抖音/视频号要短平快，小红书要「痛点 + 结果」，B站可以带信息量，知乎要像问题。同一个意思四种写法，不是截断。
3. **改标签**：小红书话题放正文，抖音 3-5 个，公众号不带标签（用合集/话题页代替）。
4. **改比例**：横竖互转先转制，别直接发导致黑边/裁切。视频号/抖音/快手竖版，B站横版。

## ACS 上的发布流程

1. 先看手机里的媒体：`social_phone_media` 列出图片/视频路径；抖音用 `douyin_phone_videos`。
2. 把平台、账号、标题、正文、话题、媒体、时间列给用户确认；用户确认后才进入下一步。
3. 抖音：
   - `douyin_platform_rules` 查平台约束，`douyin_copy_hints` 读推荐话题；
   - `douyin_publish_via_app(path, title, publish=false)` 打开编辑页并填好、停在发布页；用户再次确认后传 `publish=true`；
   - 发布后用 `douyin_verify_publish(title)` 到「我 → 作品」核对，`douyin_publish_log` 看台账。
4. 小红书/快手/视频号/B站/公众号：
   - 手机媒体从 `social_phone_media` 返回的路径里选；
   - 用各自 `*_publish` 工具，默认 `publish=false`：只打开对应发布页并尽量预填，不点发布；确认后 `publish=true`；
   - 发布后用 `*_verify_publish(title)` 核对，`*_publish_log` 留痕；工具报告卡在相册选择器、登录、验证码或页面改版时，照实说卡点，不要反复点发布。
5. 头条/知乎/微博等：用 `phone_launch_app` 打开对应 App，`phone_observe` 看屏后用 `phone_tap` 等逐步操作；网页后台用 `web_navigate`、`web_read_page`、`web_upload`。需要登录时用 `hand_to_user` 让用户自己登录，绝不索要密码或验证码。
6. 发布后在脚本里 `publish.ship` 记下平台、时间，必要时用 `publish.metrics` 补回数据字段。

## 红线

- 站外导流：任何平台的正文、字幕、口播都不写微信号/手机号/加V，一律「私信回复关键词」。
- 同一条内容不要原样连发多平台：平台会判搬运，尤其抖音↔快手、小红书↔公众号。
- 发布时间错开：同一天多平台齐发容易被识别为矩阵号批量操作，建议间隔 2 小时以上。
- 付费推广内容单独标注，别混进有机数据里污染复盘基准。

## 常见误判

- 「标题 20 字够了」——小红书 20 字是上限不是目标，12-16 字更容易读完。
- 「标签越多越好」——抖音超 5 个直接丢流量池。
- 「公众号也能发短视频」——公众号的 article 类型挂了视频号内容，转制不是换个类型就算。
- 「适配完就等于该发」——合规和内容质量是另一道闸，适配只解决格式。
