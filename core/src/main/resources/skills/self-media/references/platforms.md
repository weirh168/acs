# 各平台发布入口与操作要点

平台界面会更新，以下入口和字段只是起点；每一步用 `phone_observe` 或 `web_observe` 看当前界面，找不到入口时先看屏和返回上一页，不要凭旧坐标乱点。字数、话题数、比例限制以 App 当前界面为准。

## 抖音

- 手机端不需要电脑桥，优先走这些工具：
  1. `douyin_phone_videos` 列出手机里的视频（直接扫常见目录，不要自己打开相册猜文件名）。
  2. `douyin_copy_hints(path)` 读抖音给这条视频推荐的真实话题；有电脑桥时还会带账号定位/已有作品。`douyin_platform_rules` 查平台字数、话题等硬约束。
  3. 先给用户 3 个标题候选 + 一组话题，让用户选；用户明确确认后调用 `douyin_publish_via_app(path, title, publish=false)`，它用系统分享进抖音、点「下一步」、填标题并停在发布页；用户确认发才传 `publish=true`。
  4. 发布后用 `douyin_verify_publish(title)` 到「我 → 作品」核对；`douyin_publish_log` 看历史记录、状态和核对结果。
- 图文/多图或原生工具不可用时：`phone_launch_app` 打开 `com.ss.android.ugc.aweme` → 底部「+」→ 相册/图文 → 选图或视频 → 下一步 → 填标题、话题、封面 → 发布。每一步 observe 后再点。
- 互动与复盘工具：`douyin_comments_read(video)` 采集某条作品的评论区，`douyin_comments_ledger` 看评论台账做选题聚类；`douyin_watch` 管理关注名单，`douyin_like`/`douyin_comment` 只对关注名单生效。点赞、评论、关注必须在用户明确要求并确认内容后执行，默认 `send=false` 只打字不发送；不要批量刷互动。
- 电脑桥依赖：`douyin_status`、`douyin_profile`、`douyin_works`、`douyin_comments`、`douyin_phone_publish_plan/confirm`、`douyin_publish_plan/confirm`、`douyin_local_videos` 需要电脑上的抖音桥或已下线接口。手机上没有这些工具时，不要反复调用或说成网络错误；直接在抖音 App 操作。旧官方投稿接口可能返回「已下线」，改走 App 分享/手动发布，不要反复重试。

## 小红书

- 专用工具：`xiaohongshu_publish(title, body, media, publish=false)`。有图片/视频时优先用系统分享入口，自动打开小红书发布页并尝试预填标题正文；无媒体或分享入口失效时打开 App 的「+」入口，但媒体要从相册手动选。
- 先给用户确认标题、正文、话题、图片/视频数量和封面；确认后用 `publish=true`。默认 `publish=false` 不会点发布。
- 发布后用 `xiaohongshu_verify_publish(title)` 在「我 → 笔记」核对；`xiaohongshu_publish_log` 看记录。登录/验证码/风控交给用户，页面改版时退回 `phone_launch_app` + `phone_observe` 手动步骤。
- 手动兜底：打开 `com.xingin.xhs` → 底部中间「+」→ 图文/视频 → 从相册选图/视频（封面优先清晰竖图）→ 下一步 → 标题（20 字内，以界面计数为准）、正文（300–800 字，开头两句给结论）、话题 → 检查比例和 AI 声明 → 发布。

## 快手

- 专用工具：`kuaishou_publish(title, body, media, publish=false)`。有媒体时用系统分享到快手发布页并预填；无媒体时打开「拍摄」/「+」入口。`kuaishou_verify_publish(title)` 到「我 → 作品」核对，`kuaishou_publish_log` 看台账。
- 手动兜底：打开 `com.smile.gifmaker` → 底部中间「拍摄」或「+」→ 相册 → 选视频/图片 → 编辑/下一步 → 写标题、话题 → 发布；先确认当前登录账号，发布后核实。

## 视频号（微信）

- 专用工具：`shipinhao_publish(title, body, media, publish=false)`。会打开微信 →「发现」→「视频号」，按文字入口找「发表视频/发表/发布/创作」，并尝试在系统相册选择器里按文件名选中媒体；如果只到入口或选择器不同，工具会报告卡点，不假装发布。`shipinhao_verify_publish(title)` 和 `shipinhao_publish_log` 用于核对/留痕。
- 手动兜底：微信 `com.tencent.mm` →「发现」→「视频号」→ 右上角个人/创作者入口（或「我」→「视频号」）→ 发表视频/图文；从相册选媒体、填短标题/描述/话题 → 发表。需要登录/实名时交用户。

## B站

- 专用工具：`bilibili_publish(title, body, media, publish=false)`。会打开 B站 →「我的」→「投稿/发布/创作中心」，并尝试在系统相册选择器里按文件名选中媒体；如果选择器或页面不同而停在半路，工具会如实报告。`bilibili_verify_publish(title)` 到「我的 → 投稿/作品」核对，`bilibili_publish_log` 看台账。
- 网页兜底：`web_navigate` 打开 `https://member.bilibili.com/platform/upload/video`（需已登录）→ `web_upload` 上传工作区视频 → 填标题简介分区标签封面 → 投稿；未登录用 `hand_to_user`。
- 检查视频比例多为 16:9，封面自己生成或从视频截图。

## 公众号

- 专用工具：`gongzhonghao_publish(title, body, media, publish=false)`。会把标题/正文复制到剪贴板并在 Mika 内置浏览器打开 `https://mp.weixin.qq.com/` 后台；需要用户登录后在「新的创作 → 图文消息」粘贴、上传图片、群发。专用工具目前不直接代点公众号网页发布，`gongzhonghao_verify_publish` 会提示去后台核对，`gongzhonghao_publish_log` 记录。
- 用 `web_upload` 上传封面/图片，`web_read_page`/网页输入工具填标题、作者、正文；正文长稿可先 `write_file` 保存再复制。群发前必须确认，发布后看后台已发布列表。

## 知乎

- App 或浏览器（`zhihu.com`）：图文回答/文章走对应入口，标题问题式、开头给结论；`web_read_page` 可读目标问题确认上下文。发布前确认账号和内容，发布后在「我的 → 创作」核实。

## 微博 / 今日头条 / 百家号

- 微博：打开 `com.sina.weibo` 或 `weibo.com` → 首页「+」/发微博 → 填正文、话题、图片 → 发布；发布后到个人主页看最新微博。
- 今日头条：`com.ss.android.article.news` → 底部「+」→ 图文/视频 → 发布；百家号：`com.baidu.baijia` → 底部「+」→ 图文/动态/视频 → 发布。两者都先确认「我/我的」页登录账号。
- 今日头条写稿：先按 `references/toutiao-templates.md` 选模板；标题 20–30 字，正文 3–6 个小节，每段尽量 ≤75 字，结尾用一个具体问题收尾；`article_check --platform toutiao` 会检查标题 20–30 字、正文 800–2500 字和小标题。
- 这些平台可能有「首发」「原创」「AI 生成」等声明，按页面真实选项如实勾选。

## 通用发布核对表

- [ ] 当前账号正确（看昵称/头像）
- [ ] 标题、正文、话题在当前界面限制内
- [ ] 媒体文件选对（图片/视频数量、顺序、封面）
- [ ] 发布时间/定时符合用户要求
- [ ] 用户已明确确认发布
- [ ] 发布后回作品列表/后台核实成功，记入发布记录
