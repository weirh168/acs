package com.wangzan101.mika.core.assembly

import com.wangzan101.mika.core.agent.CoreSections
import com.wangzan101.mika.core.agent.DO_STEPS_TOOL
import com.wangzan101.mika.core.cap.phone.AppPacing
import com.wangzan101.mika.core.cap.phone.PHONE
import com.wangzan101.mika.core.cap.phone.PhoneCapability
import com.wangzan101.mika.core.cap.root.RootCapability
import com.wangzan101.mika.core.cap.root.RootGroup
import com.wangzan101.mika.core.cap.root.RootPort
import com.wangzan101.mika.core.cap.sandbox.SandboxCapability
import com.wangzan101.mika.core.cap.sandbox.SANDBOX
import com.wangzan101.mika.core.cap.sandbox.SandboxGroup
import com.wangzan101.mika.core.cap.sandbox.SandboxPort
import com.wangzan101.mika.core.cap.web.WEB
import com.wangzan101.mika.core.cap.web.WebCapability
import com.wangzan101.mika.core.cap.web.WebGroup
import com.wangzan101.mika.core.cap.web.WebPort
import com.wangzan101.mika.core.uistate.IdleScroll
import com.wangzan101.mika.core.cap.web.PagePacing
import com.wangzan101.mika.core.uistate.PlacePace
import com.wangzan101.mika.core.cap.mcp.McpConnection
import com.wangzan101.mika.core.general.GeneralGroup
import com.wangzan101.mika.core.knowledge.GuideCatalog
import com.wangzan101.mika.core.memory.MemoryStore
import com.wangzan101.mika.core.record.RunRecords
import com.wangzan101.mika.core.memory.ProfileStore
import com.wangzan101.mika.core.memory.UserUtterances
import com.wangzan101.mika.core.skills.PersonalSkills
import com.wangzan101.mika.core.uistate.ScreenPort
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.LegacyNames
import com.wangzan101.mika.core.tool.ToolConfig
import com.wangzan101.mika.core.tool.ToolDispatcher
import com.wangzan101.mika.core.tool.ToolIndex
import com.wangzan101.mika.core.vision.ImageOps
import com.wangzan101.mika.core.vision.VisionService
import com.wangzan101.mika.core.workspace.WorkspacePathCheck
import com.wangzan101.mika.core.run.RunId
import com.wangzan101.mika.core.run.RunSpec
import com.wangzan101.mika.core.trigger.Scheduled
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.ScheduleAdmin
import com.wangzan101.mika.core.child.ChildRunHost
import com.wangzan101.mika.core.userscreen.UserScreenSource

/**
 * 一个任务的工具:装上手机、网页、沙箱三种能力和核心工具。这是唯一同时认识几种能力的地方。
 * 没给端口的能力照样装上(工具都不提供),按名字查声明时它们的工具也查得到。root 命令例外:没给端口就整个不装。
 */
fun toolDispatcher(
    screen: ScreenPort,
    visionEnabled: Boolean = false,
    /** 只读的知识与技能目录;为空时不提供 knowledge_search / knowledge_read / skill_search / skill_read。 */
    skills: GuideCatalog? = null,
    /** 读屏时另截一张画面给运行记录(看不了图的模型也留画面)。 */
    recordFrames: Boolean = false,
    /** 看图模型;为空(设置里没有能看图的模型)时不提供视觉类工具。 */
    vision: VisionService? = null,
    /** 读图模型(打开照片、技能插图时用);为空时与 [vision] 相同。 */
    pictureVision: VisionService? = null,
    /** 内置浏览器;为空时不提供任何网页工具,只有手机界面。 */
    web: WebPort? = null,
    /** 网页上传的工作区路径检查(规范化、符号链接解析由 app 侧做)。 */
    workspacePath: ((String) -> WorkspacePathCheck)? = null,
    /** 网页一页一页看的节奏(换页前补足停留,见 [PagePacing]);默认不等。 */
    webPacing: () -> PagePacing = { PagePacing.Off },
    /** 网站对浏览快慢的要求(按主机名);默认按 [skills] 里站点知识的 pace。 */
    webPlacePace: (String) -> PlacePace = { host -> PlacePace.of(skills?.sitePace(host)) },
    /** 网页停留时轻轻滚几下页面(见 [IdleScroll]);默认不滚。 */
    webIdleScroll: () -> IdleScroll? = { null },
    /** 在 App 里一步一步操作的节奏(改动屏幕的动作之前补足停留,见 [AppPacing]);默认不等。 */
    appPacing: () -> AppPacing = { AppPacing.Off },
    /** 按包名取节奏；默认用 [appPacing] 的一个。 */
    appPacingFor: (String?) -> AppPacing = { appPacing() },
    /** App 对浏览快慢的要求(按包名);默认按 [skills] 里 App 知识的 pace。 */
    appPace: (String) -> PlacePace = { pkg -> PlacePace.of(skills?.appPace(pkg)) },
    /** App 里新的一屏上的停留时轻轻滚几下(见 [IdleScroll]);默认不滚。 */
    appIdleScroll: () -> IdleScroll? = { null },
    /** 跨读屏的稳定编号:读屏给模型编号和 s<N>,动作前翻译回端口编号。 */
    stableRefs: Boolean = false,
    /** 写操作成功后等界面稳定再读一屏,把与上一屏的差异放进结果的 screen 字段;隐含 [stableRefs]。 */
    inlineScreen: Boolean = false,
    /** 先给模型元素表；只在元素信息明显不足时自动附图。动作仍带回元素变化。 */
    adaptiveVision: Boolean = false,
    /** 提速开关 deepLinks:提供打开链接的工具。 */
    deepLinks: Boolean = false,
    /** 记忆;和 [utterances] 都给了才提供 memory_search / memory_save / memory_edit。 */
    memory: MemoryStore? = null,
    profile: ProfileStore? = null,
    /** 用户本次说过的话,memory_save / memory_edit 的引文据此校验;AgentLoop 往里加。 */
    utterances: UserUtterances? = null,
    /** 本次任务所在的对话;记进记忆的出处。 */
    conversationId: String? = null,
    /** Linux 沙箱;设备支持时提供沙箱工具(没准备好时工具调用会等它)。 */
    sandbox: SandboxPort? = null,
    /** 本次任务的工作区(对话 ID)。 */
    workspace: () -> String = { "default" },
    /** 沙箱开始跑一条命令或脚本时(任务卡片显示「沙箱:…」)。 */
    onSandboxCommand: (String) -> Unit = {},
    /** 沙箱里 `mika progress` 报的进度。 */
    onSandboxProgress: (String) -> Unit = {},
    /** 沙箱工具在等运行环境准备好(任务卡片显示「正在准备」)。 */
    onSandboxPreparing: () -> Unit = {},
    /** 开始跑技能脚本时;不给就按 [onSandboxCommand] 报。 */
    onSandboxScript: ((String) -> Unit)? = null,
    /** 发给主模型的图统一编码用;为空时原样发。 */
    imageOps: ImageOps? = vision?.ops,
    /** 生图:给描述,返回一句结果(保存路径);为空时不提供 acs_draw。 */
    imageGen: (suspend (prompt: String) -> com.wangzan101.mika.core.cap.imagegen.ImageGenResult)? = null,
    /** 生视频:同 imageGen 的形状;为空时不提供 acs_video。 */
    videoGen: (suspend (prompt: String) -> com.wangzan101.mika.core.cap.imagegen.ImageGenResult)? = null,
    /** 开局约束允许的能力；旧调用方不传时仍得到今天的工具。 */
    runSpec: RunSpec = RunSpec(RunId("legacy"), "legacy", "legacy"),
    /** 这次任务接上的所有外部 MCP 端点(不分来源,调用方在一处拼好);每个成为一个能力,按 serverId 区分。 */
    mcpServers: List<McpConnection> = emptyList(),
    /** 存下一个定时任务,并说明能不能准时(见 [Scheduled])。 */
    scheduleTrigger: ((TriggerDefinition) -> Scheduled)? = null,
    scheduleAdmin: ScheduleAdmin? = null,
    childHost: ChildRunHost? = null,
    /** 这个对话里用户发来的屏幕;给了而这次的话或之前几轮里带着屏幕时提供 view_user_screen。 */
    userScreens: UserScreenSource? = null,
    /** 用户的个人技能;和 [skills]、[utterances] 都给了才提供 skill_save(用户要求时写下或改一份个人技能)。 */
    personalSkills: PersonalSkills? = null,
    /** 改 Mika 自己设置的白名单入口;为空时不提供 settings_list、settings_set(见 [SelfConfig])。 */
    selfConfig: com.wangzan101.mika.core.settings.SelfConfig? = null,
    /** 存下的运行记录;给了、而这个对话之前有记过运行的轮次时提供 history_read(查之前几轮读到的东西)。 */
    runRecords: RunRecords? = null,
    /** 以 root 跑命令(已 root 的手机上用户打开了「允许 Mika 执行 root 命令」才给);为空时 root 工具不登记。 */
    root: RootPort? = null,
    /** 用户配置并启用的通用网页搜索;为空时保持原有浏览器搜索路径。 */
    webSearch: com.wangzan101.mika.core.search.WebSearch? = null,
    /** 读 Mika 自己的状态;只对手机上、有用户的 UI 主任务给。 */
    self: com.wangzan101.mika.core.self.SelfPort? = null,
    /** 操作 Mika 自己的界面/文件/通知/剪贴板;用户打开「允许 Mika 操作自己的界面」时才给。 */
    selfOperate: com.wangzan101.mika.core.self.SelfPort? = null,
    phoneCalls: com.wangzan101.mika.core.calls.PhoneCallPort? = null,
    /** 跨会话任务摘要;给了才提供 task_memory_search / task_memory_timeline / task_memory_step。 */
    taskMemory: com.wangzan101.mika.core.memory.TaskMemoryStore? = null,
    /** 这两天的通知原文和存着的各天、各周、各月的归纳(主动能力攒下的、够格带进任务的);给了才提供 notices_read。 */
    notices: com.wangzan101.mika.core.proactive.NoticeSource? = null,
    /** 手动录制的宏:空表示这个任务没有可用录制(就不装这两个工具)。 */
    macros: com.wangzan101.mika.core.macro.MacroPort? = null,
  /** 抖音(走电脑上的官方 CLI):空表示没配桥,这组工具不出现。 */
  douyin: com.wangzan101.mika.core.douyin.DouyinPort? = null,
  /** 把视频交给抖音 App(系统分享),不经过电脑;null 表示这台手机上不支持。 */
  douyinShare: (suspend (String, String, Boolean) -> String)? = null,
  /** 发布台账读取:返回最近几条。 */
  douyinPublishLog: (() -> String)? = null,
  /** 发布后按需核对。 */
  douyinVerifyPublish: (suspend (String) -> String)? = null,
  /** 采集别人视频的评论区。 */
  douyinReadComments: (suspend (String, Int) -> String)? = null,
  /** 读评论台账。 */
  douyinCommentsLedger: ((String?, Int) -> String)? = null,
  /** 关注名单(点赞/评论只对这些账号生效)。 */
  douyinWatch: ((String, String) -> String)? = null,
  /** 点赞。 */
  douyinLike: (suspend (String) -> String)? = null,
  /** 评论(dry-run 默认)。 */
  douyinComment: (suspend (String, String, Boolean) -> String)? = null,
  /** 手机本地视频列表(不依赖电脑桥)。 */
  douyinPhoneVideos: (suspend () -> String)? = null,
  /** 手机端文案素材(推荐话题不依赖电脑桥)。 */
  douyinCopyHints: (suspend (String?) -> String)? = null,
  /** 小红书/快手/视频号/B站/公众号的发布实现。 */
  social: com.wangzan101.mika.core.social.SocialPort? = null,
  mobileOffline: Boolean = false,
  mobileLowPower: Boolean = false,
  mobileLowPowerNow: (() -> Boolean)? = null,
  audit: ((String) -> Unit)? = null,
): ToolDispatcher {
    val screenshotStore = sandbox?.takeIf {
        it.status() !is com.wangzan101.mika.core.cap.sandbox.SandboxStatus.Unsupported &&
            !runSpec.readOnly && runSpec.provenance.origin != com.wangzan101.mika.core.run.RunOrigin.Child &&
            (runSpec.capabilities == null || "sandbox" in runSpec.capabilities)
    }?.let { com.wangzan101.mika.core.cap.sandbox.WorkspaceScreenshots(it, workspace) }
    val config = ToolConfig(visionEnabled, skills, recordFrames, vision, pictureVision ?: vision, inlineScreen, adaptiveVision, memory, profile, utterances, conversationId,
        imageOps, scheduleTrigger, scheduleAdmin, runSpec, childHost, userScreens, personalSkills, selfConfig, runRecords, webSearch, self, selfOperate,
        screenshotStore?.let { store -> { path, png -> store.save(path, png) } }, taskMemory = taskMemory, notices = notices,
        mobileOffline = mobileOffline, mobileLowPower = mobileLowPower, mobileLowPowerNow = mobileLowPowerNow, audit = audit)
    val providers: List<CapabilityProvider> = listOf(
        object : CapabilityProvider {
            override val id = PHONE
            override fun open(spec: RunSpec) =
                PhoneCapability(screen, deepLinks, appPacing(), appPace, appIdleScroll(), appPacingFor)
        },
        object : CapabilityProvider {
            override val id = WEB
            override fun open(spec: RunSpec) = WebCapability(web, workspacePath, webPacing(), webPlacePace, webIdleScroll())
        },
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.imagegen.IMAGE_GEN
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.cap.imagegen.ImageGenCapability(imageGen)
        },
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.imagegen.VIDEO_GEN
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.cap.imagegen.VideoGenCapability(videoGen)
        },
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.macro.MACRO
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.macro.MacroCapability(macros)
        },
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.douyin.DOUYIN
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.douyin.DouyinCapability(
                douyin, douyinShare, douyinPublishLog, douyinVerifyPublish, douyinReadComments,
                douyinCommentsLedger, douyinWatch, douyinLike, douyinComment,
                douyinPhoneVideos, douyinCopyHints,
            )
        },
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.social.SOCIAL
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.social.SocialCapability(social)
        },
        object : CapabilityProvider {
            override val id = SANDBOX
            override fun open(spec: RunSpec) = SandboxCapability(sandbox, workspace, visionEnabled,
                onSandboxCommand, onSandboxProgress, onSandboxPreparing, onSandboxScript)
        },
    ) + listOfNotNull(root?.let { port ->
        object : CapabilityProvider {
            override val id = RootCapability.KEY.name
            override fun open(spec: RunSpec) = RootCapability(port)
        }
    }, phoneCalls?.let { port ->
        object : CapabilityProvider {
            override val id = "calls"
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.calls.PhoneCallsCapability(port)
        }
    }, com.wangzan101.mika.core.cap.interpret.InterpretPorts.port?.let { port ->
        // 语音同传：端口由 App 装进来（没配 Key 就不装），没装就没有这组工具
        object : CapabilityProvider {
            override val id = com.wangzan101.mika.core.cap.interpret.INTERPRET
            override fun open(spec: RunSpec) = com.wangzan101.mika.core.cap.interpret.InterpretCapability(port)
        }
    }) + mcpServers.map(::McpClientProvider)
    return RunAssembler(providers).assemble(runSpec, config, stableRefs, FORMER_PREFIX, RENAMED, RETIRED, MOVED)
}

/** 改名前各能力工具名的前缀:手机的没有前缀,网页的是 browser_。 */
private val FORMER_PREFIX = mapOf(PHONE to "", WEB to "browser_")
/** 屏幕工具第二次改名时动词部分的变化(以前 → 现在),手机、网页两套一样。 */
private val SCREEN_VERBS_MOVED = mapOf(
    "dump_elements" to "list_elements", "locate_on_screen" to "find_visually",
    "screen_description" to "describe", "check_screen" to "diagnose",
)

/** 除了前缀,其余部分也改过的(现在的名字 → 最早的名字;第二次改名的屏幕工具最早是几块屏共用的那个名字)。 */
private val RENAMED = mapOf("web_wait_for" to "browser_wait") +
    SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$now" to old } }

/**
 * 整个换了名字的(以前的名字 → 现在的名字)。一个拆成知识、技能两个的列两个:模型调旧名时按参数挑(见 [LegacyNames.replacements]),
 * 文字里的旧名两个都写上。
 */
private val MOVED: Map<String, List<String>> = mapOf(
    "find_skills" to listOf("knowledge_search", "skill_search"),
    "skill_view" to listOf("knowledge_read", "skill_read"),
    "run_script" to listOf("run_bundled_script"),
    "report_barrier" to listOf("handle_obstacle"),
    "report_failure" to listOf("end_not_done"),
    "request_input" to listOf("ask_user"),
    "user_takeover" to listOf("hand_to_user"),
    "recall_screenshot" to listOf("view_past_screens"),
) + SCREEN_VERBS_MOVED.flatMap { (old, now) -> listOf(PHONE, WEB).map { "${it}_$old" to listOf("${it}_$now") } }

/** 去掉了、没有替代工具的(以前的名字 → 现在怎么做):以前用工具交结果,现在不带调用的回复就是回答。 */
private val RETIRED = mapOf(
    "finish" to "reply to the user with your answer as text, without calling any tool",
    "phone_ask_app_ai" to "read the app's own screens yourself (asking an app's built-in AI assistant is no longer available)",
)

/** 改名前的工具名 → 现在的名字(读旧的路线、运行记录、个人技能时用)。 */
fun legacyNames(): LegacyNames =
    LegacyNames(knownTools(), FORMER_PREFIX, RENAMED, retired = RETIRED, moved = MOVED)

/** 读运行记录用的工具声明:改名前记下的旧名也认成现在的工具(动作、能力相同),旧的记录和新的评分一样。 */
fun recordedTools(): ToolIndex = legacyNames().let { legacy -> ToolIndex(allTools()) { legacy.resolve(it) } }

/** Mika 所有可能提供的工具,按发给模型的顺序。 */
internal fun allTools(): List<AgentTool> =
    com.wangzan101.mika.core.cap.imagegen.ImageGenCapability({ com.wangzan101.mika.core.cap.imagegen.ImageGenResult("", null) }).tools() +
    com.wangzan101.mika.core.cap.imagegen.VideoGenCapability({ com.wangzan101.mika.core.cap.imagegen.ImageGenResult("", null) }).tools() + GeneralGroup.tools + PhoneCapability.tools() + WebGroup.tools + SandboxGroup.tools + RootGroup.tools + com.wangzan101.mika.core.calls.callAgentTools + com.wangzan101.mika.core.cap.interpret.InterpretGroup.tools

/** Mika 所有可能提供的工具的声明。 */
fun knownTools(): ToolIndex = ToolIndex(allTools())

/** Mika 所有可能提供的工具名(技能文档里提到的工具名据此校验)。 */
fun knownToolNames(): Set<String> = knownTools().names + DO_STEPS_TOOL +
    com.wangzan101.mika.core.douyin.DOUYIN_TOOL_NAMES +
    com.wangzan101.mika.core.social.SOCIAL_TOOL_NAMES
