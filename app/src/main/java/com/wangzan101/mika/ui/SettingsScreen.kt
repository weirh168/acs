package com.wangzan101.mika.ui

import com.wangzan101.mika.ui.components.SearchField

import androidx.compose.ui.unit.dp

import androidx.compose.foundation.layout.padding

import androidx.compose.foundation.layout.fillMaxWidth

import androidx.compose.ui.unit.sp

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.settings.ProviderConnection
import android.app.ActivityManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.wangzan101.mika.ui.components.MikaDialog
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.capsule.CapsuleMode
import com.wangzan101.mika.capsule.CapsuleSetup
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.agent.SpeedFlags
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.shell.BuiltinShellStatus
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.Problem
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.WirelessDebuggingSwitch
import com.wangzan101.mika.settings.NetProxyStore
import com.wangzan101.mika.settings.WebSearchConfig
import com.wangzan101.mika.settings.WebSearchSettings
import com.wangzan101.mika.cap.web.WebProxy
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.settings.notificationOverview
import com.wangzan101.mika.task.ParallelCapability
import com.wangzan101.mika.task.PluginUiFiles
import com.wangzan101.mika.task.PluginPermissions
import com.wangzan101.mika.task.BackupActions
import com.wangzan101.mika.task.PresetOption
import com.wangzan101.mika.task.PresetFiles
import com.wangzan101.mika.ui.components.ButtonKind
import com.wangzan101.mika.ui.components.ButtonSize
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.PillTone
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.StateCard
import com.wangzan101.mika.ui.components.StatusPill
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.wechat.WechatConnectionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设置里能进入的子页面;[Home] 是设置首页,[Advanced] 集中放置连接、维护和工程能力。 */
private enum class SettingsPage { Home, MyData, Routes, Presets, Advanced, AppAccess, PhoneOps, Calls, Translate, Wechat, DuringWork, Capsule, Language, Notifications, ReminderVoice, Recommendations, Sandbox, Recovery, SelfCheck, ComputerAccess, McpServers, Root, Developer, RunStats, Proactive, Diagnostics, Macro, Douyin }

/**
 * 设置首页每行的搜索别名:前几个是原来就有的中文关键词,后面追加英文同义词,英文界面也搜得到。
 * 匹配还是 [SettingsContent] 里的 hit(...) 做(contains,不分大小写),这里只放词表。
 */
private object SettingsSearchAliases {
    val CALLS = arrayOf("打电话", "接电话", "call", "calls", "phone", "dial", "answer")
    val PHONE_OPS = arrayOf("无障碍", "权限", "accessibility", "permission", "phone control")
    val DURING_WORK = arrayOf("节奏", "声音", "pace", "rhythm", "sound", "voice")
    val CAPSULE = arrayOf("悬浮", "胶囊", "capsule", "floating", "overlay")
    val LANGUAGE = arrayOf("字体", "深浅色", "font", "theme", "dark", "light", "appearance")
    val PERSONAL_START = arrayOf("启动", "首屏", "launch", "startup", "start", "boot")
    val MODEL = arrayOf("大模型", "服务商", "Token", "model", "provider", "llm")
    val WECHAT = arrayOf("微信", "wechat", "weixin")
val NOTIFICATIONS = arrayOf("弹窗", "通知", "notification", "popup", "alert")
val REMINDER_VOICE = arrayOf("提醒", "播报", "语音", "reminder", "voice", "dnd", "打扰")
    val MEMORY = arrayOf("记忆", "数据", "memory", "data")
    val ARCHIVE = arrayOf("归档", "收起", "archive", "collapse")
    val APP_ACCESS = arrayOf("权限", "屏幕", "permission", "screen", "access")
    val RECOMMENDATIONS = arrayOf("推荐", "首页", "recommend", "suggestion", "suggest")
    val ADVANCED = arrayOf("代理", "其他", "proxy", "advanced", "other")
    val ABOUT = arrayOf("版本", "更新", "version", "update")
}

/**
 * 设置页:总状态卡 + 常用 / 我的数据 / 其他。高级与其他只增加一层,各子页返回来时的页面。
 * 模型页由 [onOpenModels]、记忆与数据由 [onOpenMemory]、关于页由 [onOpenAbout] 交给 Activity。
 * 修复动作由 [onFix] 交给 Activity 去做(请求权限、跳转系统设置)。
 */
@Composable
fun SettingsScreen(
    store: ProviderStore,
    status: SystemStatus,
    androidRelease: String,
    onFix: (Fix) -> Unit,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenPlans: () -> Unit = {},
    onOpenMemory: (() -> Unit)? = null,
    /** 任务运行里的「自主模式」:当前值和换它的办法。 */
    autonomous: Boolean = false,
    onAutonomous: (Boolean) -> Unit = {},
    /** 查到的新版本号;有它时「关于 Mika」一行写「x 可更新」带红点。 */
    updateVersion: String? = null,
    onOpenAbout: () -> Unit = {},
    /** 外部 MCP server 设置(outbound);为空时不显示入口。 */
    mcpServers: com.wangzan101.mika.settings.McpServerStore? = null,
    /** 接打电话此刻是否开着;null 表示调用方没传。 */
    callsEnabled: Boolean? = null,
    presets: List<PresetOption> = emptyList(),
    selectedPreset: String? = null,
    creatorMode: Boolean = false,
    onRefreshPresets: () -> Unit = {},
    onSelectPreset: (String?) -> Unit = {},
    onSetPresetEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onCreatorMode: (Boolean) -> Unit = {},
    onStartCreator: () -> Unit = {},
) {
    val configs by store.configs.collectAsState()
    val roles by store.roles.collectAsState()
    // 开发者选项里的「看图定位已验证」跟着看图模型(看图用主模型时是主模型那条配置)
    val visionConfig = remember(configs, roles) { store.configFor(ModelRole.Vision) }
    var page by rememberSaveable { mutableStateOf(SettingsPage.Home) }
    var explaining by remember { mutableStateOf<Problem?>(null) }
    // 「完全退出」先问一句:任务、胶囊和通知都会停
    var confirmingQuit by remember { mutableStateOf(false) }

    fun fix(f: Fix) = if (f == Fix.AddModel) onOpenModels() else onFix(f)
    val onProblem: (Problem) -> Unit = { p -> StatusCopy.directFix(p)?.let(::fix) ?: run { explaining = p } }

    // 并行任务的上限只在实验开关 parallelTasks 打开时出现;设备能力按此刻算,第二块屏建失败过就按失败算
    val context = LocalContext.current
    val accessibilityOn = accessibilityReady()
    val mcpServersState = mcpServers?.servers?.collectAsState()
    val recommendedTasks = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).recommendedTasks }
    val root = remember { com.wangzan101.mika.cap.phone.PhoneServices.of(context).shellManager.root }
    val rootState by root.state.collectAsState()
    LaunchedEffect(Unit) { root.refresh() }
    val wechat = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).wechat }
    val wechatState by wechat.state.collectAsState()
    val flags = remember { FeatureFlags.get(context) }
    var personalStart by remember { mutableStateOf(flags.personalStart()) }
    var parallelMax by remember { mutableIntStateOf(flags.parallelMax()) }
    var keepScreenOn by remember { mutableStateOf(flags.keepScreenOn()) }
    var muteTarget by remember { mutableStateOf(flags.muteTarget()) }
    var operatingPace by remember { mutableStateOf(flags.operatingPace()) }
    var humanPaceApps by remember { mutableStateOf(flags.humanPaceApps()) }
    var humanPaceScoped by remember { mutableStateOf(flags.humanPaceScoped()) }
    var stepLimit by remember { mutableStateOf(flags.taskStepLimit()) }
    var tokenBudget by remember { mutableStateOf(flags.taskTokenBudget()) }
    var selfConfig by remember { mutableStateOf(flags.selfConfig()) }
    var degradedScreen by remember { mutableStateOf(flags.degradedScreen()) }
    var selfOperate by remember { mutableStateOf(flags.selfOperate()) }
    var pipOperate by remember { mutableStateOf(flags.pipOperate()) }
    var externalSchedule by remember { mutableStateOf(flags.externalSchedule()) }
    var wirelessDebugging by remember { mutableStateOf(WirelessDebuggingSwitch.enabled(context)) }
    var autoArchiveDays by remember { mutableStateOf(flags.autoArchiveDays()) }
    var editingAutoArchive by remember { mutableStateOf(false) }
    val capsuleMode by remember(flags) { flags.capsuleModeChanges() }.collectAsState(flags.capsuleMode())
    var capsuleIdleOpacity by remember { mutableStateOf(flags.capsuleIdleOpacity()) }
    var capsuleCardScale by remember { mutableStateOf(flags.capsuleCardScale()) }
    // 换语言时界面会重建,这里每次进来读一次即可
    val language = remember { AppLanguage.current(context) }
    val runtimeLimit by (context.applicationContext as com.wangzan101.mika.MikaApp).taskState.parallelLimit.collectAsState()
    var speed by remember { mutableStateOf(flags.speedFlags()) }
    val scope = rememberCoroutineScope()
    // 1.52:「学到的做法」从这里能进做法列表(每条能停用/删除、展开看步骤)
    var routesCount by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(page) {
        if (page == SettingsPage.MyData) routesCount = withContext(Dispatchers.IO) {
            runCatching { com.wangzan101.mika.replay.FileRouteStore.shared(context).count() }.getOrNull()
        }
    }
    val sandboxStatus by remember { SandboxState.get(context) }.status.collectAsState()
    // 网络代理:只在这里改;读设置要解密、看浏览器支不支持要加载 WebView,都放到后台
    val proxies = remember { NetProxyStore.get(context) }
    var proxy by remember { mutableStateOf<String?>(null) }
    var browserProxy by remember { mutableStateOf<WebProxy.Mode?>(null) }
    var editingProxy by remember { mutableStateOf(false) }
    LaunchedEffect(proxy) {
        if (proxy == null) proxy = withContext(Dispatchers.IO) { proxies.get() }
        browserProxy = withContext(Dispatchers.IO) { WebProxy.mode() }
    }
    val searchSettings = remember { WebSearchSettings.get(context) }
    var webSearch by remember { mutableStateOf<WebSearchConfig?>(null) }
    var editingSearch by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { webSearch = withContext(Dispatchers.IO) { searchSettings.get() } }
    val mcp = remember { (context.applicationContext as com.wangzan101.mika.MikaApp).mcp }
    val mcpNetworkOn by mcp.settings.enabled.collectAsState()
    val mcpUsbOn by mcp.usb.enabled.collectAsState()
    val mcpOn = mcpNetworkOn || mcpUsbOn
    val parallel = if (!speed.parallelTasks) null else ParallelSetting(
        parallelMax,
        ParallelCapability.detect(
            status.sdkInt, context.getSystemService(ActivityManager::class.java).isLowRamDevice, parallelMax,
            secondDisplayFailed = runtimeLimit.reason == ParallelCapability.SECOND_DISPLAY_FAILED,
        ),
    )
    // 开发者选项只在调试版和性能测试版里列出:发布版的各开关按评测结果统一定默认值
    val showDeveloper = com.wangzan101.mika.record.DetailedTraces.supportedBuild
    val toHome = { page = SettingsPage.Home }
    val toAdvanced = { page = SettingsPage.Advanced }
    val back = {
        page = when (page) {
            SettingsPage.RunStats, SettingsPage.Proactive -> SettingsPage.Developer
            SettingsPage.SelfCheck -> SettingsPage.Recovery
            SettingsPage.Sandbox, SettingsPage.Recovery, SettingsPage.ComputerAccess,
            SettingsPage.McpServers, SettingsPage.Root, SettingsPage.Developer, SettingsPage.Macro, SettingsPage.Douyin -> SettingsPage.Advanced
            SettingsPage.Routes -> SettingsPage.MyData
            else -> SettingsPage.Home
        }
    }

    if (page != SettingsPage.Home) BackHandler { back() }

    val visiblePage = when {
        !showDeveloper && (page == SettingsPage.Developer || page == SettingsPage.RunStats || page == SettingsPage.Proactive) -> SettingsPage.Home
        page == SettingsPage.Root && !rootState.suPresent -> SettingsPage.Advanced
        else -> page
    }
    when (visiblePage) {
        SettingsPage.MyData -> MyDataScreen(
            counts = run {
                // 记忆走 Flow,对话取一次列表;登录与学到做法暂时还没有读数接口,如实留 0
                val app = context.applicationContext as com.wangzan101.mika.MikaApp
                val memories by remember(app) { app.memory.items() }.collectAsState()
                val conversations = remember(app) { runCatching { app.conversations.list() }.getOrDefault(emptyList()) }
                MyDataCounts(memories = memories.size, conversations = conversations.size, learned = routesCount ?: 0)
            },
            onBack = toHome,
            onManageMemories = { onOpenMemory?.invoke() },
            onManageLearned = { page = SettingsPage.Routes },

            onClearAll = {
                val app = context.applicationContext as com.wangzan101.mika.MikaApp
                // 记忆:stripMemory(空集) 表示一条都不留;对话:逐个删
                runCatching { app.memory.stripMemory(emptySet()) }
                runCatching { app.conversations.list().forEach { app.conversations.delete(it.id) } }
            },
        )
        SettingsPage.Routes -> {
            val app = context.applicationContext as com.wangzan101.mika.MikaApp
            val routeStore = remember(app) { com.wangzan101.mika.replay.FileRouteStore.shared(app) }
            var routes by remember { mutableStateOf<List<com.wangzan101.mika.core.replay.Route>?>(null) }
            fun reload() { scope.launch { routes = withContext(Dispatchers.IO) { runCatching { routeStore.all() }.getOrNull() } } }
            LaunchedEffect(Unit) { reload() }
            RoutesScreen(
                routes,
                skip = remember(routes) { runCatching { routeStore.skipNote() }.getOrNull() },
                replayOn = speed.replay,
                onReplay = { on -> flags.setSpeed(speed.copy(replay = on)); speed = speed.copy(replay = on) },
                onToggle = { id -> scope.launch { withContext(Dispatchers.IO) { routeStore.update(id) { r -> r.copy(disabled = !r.disabled) } }; reload() } },
                onDelete = { id -> scope.launch { withContext(Dispatchers.IO) { routeStore.remove(id) }; reload() } },
                onClear = { scope.launch { withContext(Dispatchers.IO) { routeStore.clear() }; reload() } },
                // 改名只影响显示:匹配仍按原话模板,不给它设名字就清掉
                onRename = { id, label -> scope.launch { withContext(Dispatchers.IO) { routeStore.update(id) { r -> r.copy(label = label) } }; reload() } },
                onBack = { page = SettingsPage.MyData },
            )
        }
        SettingsPage.Presets -> PresetSettingsContent(
            presets = presets,
            selectedPreset = selectedPreset,
            creatorMode = creatorMode,
            onRefreshPresets = onRefreshPresets,
            onSelectPreset = onSelectPreset,
            onSetPresetEnabled = onSetPresetEnabled,
            onCreatorMode = onCreatorMode,
            onStartCreator = onStartCreator,
            onBack = { page = SettingsPage.Home },
        )
        SettingsPage.Home -> SettingsContent(
            status = status, androidRelease = androidRelease,
            mainModel = roles.main?.let { id -> configs.firstOrNull { it.id == id } }?.let(ProviderConnection::displayName),
            onBack = onBack, onProblem = onProblem, onOpenModels = onOpenModels,
            onOpenPhoneOps = { page = SettingsPage.PhoneOps },
            onOpenCalls = { page = SettingsPage.Calls },
                onOpenTranslate = { page = SettingsPage.Translate },
            wechatState = wechatState, wechatBound = wechat.store.account() != null,
            onOpenWechat = { page = SettingsPage.Wechat },
            onOpenAppAccess = { page = SettingsPage.AppAccess },
            onOpenDuringWork = { page = SettingsPage.DuringWork },
            capsuleMode = capsuleMode, onOpenCapsule = { page = SettingsPage.Capsule },
onOpenNotifications = { page = SettingsPage.Notifications },
onOpenReminderVoice = { page = SettingsPage.ReminderVoice },
            language = language, onOpenLanguage = { page = SettingsPage.Language },
            personalStart = personalStart,
            onPersonalStart = { flags.setPersonalStart(it); personalStart = it },
            wirelessDebugging = wirelessDebugging,
            onWirelessDebugging = {
                WirelessDebuggingSwitch.setEnabled(context, it)
                wirelessDebugging = it
            },
            autoArchiveDays = autoArchiveDays,
            onOpenAutoArchive = { editingAutoArchive = true },
            onOpenMemory = { page = SettingsPage.MyData },
        callsEnabled = callsEnabled,
            onOpenRecommendations = { page = SettingsPage.Recommendations },
            onOpenPlans = onOpenPlans,
            onOpenAdvanced = { page = SettingsPage.Advanced },
            onOpenPresets = { onRefreshPresets(); page = SettingsPage.Presets },
versionName = BuildConfig.VERSION_NAME, updateVersion = updateVersion, onOpenAbout = onOpenAbout,
)
SettingsPage.ReminderVoice -> ReminderVoiceSettingsScreen(
onFix = onFix,
onBack = { page = SettingsPage.Home },
)
SettingsPage.Advanced -> AdvancedSettingsContent(
            proxy = proxy, proxyNote = proxy?.let { NetProxyCopy.subtitle(it, browserProxy) }, onOpenProxy = { editingProxy = true },
            modelBaseUrl = configs.firstOrNull()?.baseUrl,
            onClearProxy = {
                scope.launch {
                    withContext(Dispatchers.IO) { proxies.set("") }
                    proxy = withContext(Dispatchers.IO) { proxies.get() }
                }
            },
            webSearch = webSearch, onOpenWebSearch = { editingSearch = true },
            sandbox = sandboxStatus, onOpenSandbox = { page = SettingsPage.Sandbox },
            showRecovery = status.sdkInt >= Prerequisites.MIN_SDK, onOpenRecovery = { page = SettingsPage.Recovery },
            computerAccess = mcpOn, onOpenComputerAccess = { page = SettingsPage.ComputerAccess },
            mcpServersCount = mcpServersState?.value?.size, onOpenMcpServers = { page = SettingsPage.McpServers },
            showRoot = rootState.suPresent, rootCommands = rootState.commands, onOpenRoot = { page = SettingsPage.Root },
            showDeveloper = showDeveloper, onOpenDeveloper = { page = SettingsPage.Developer },
            onOpenDiagnostics = { page = SettingsPage.Diagnostics },
            onOpenMacro = { page = SettingsPage.Macro },
        onOpenDouyin = { page = SettingsPage.Douyin },
            onBack = toHome,
            onQuit = { confirmingQuit = true },
        )
        SettingsPage.AppAccess -> AppAccessScreen(onBack = toHome)
        SettingsPage.Wechat -> WechatSettingsScreen(wechat, onBack = toHome)
        SettingsPage.PhoneOps -> PhoneOpsScreen(
            status, androidRelease, onProblem,
            onRepair = { onFix(Fix.RepairPhoneHelper) }, onUnpair = { onFix(Fix.UnpairPhoneHelper) }, onBack = toHome,
        )
        SettingsPage.Calls -> CallSettingsScreen((context.applicationContext as com.wangzan101.mika.MikaApp).calls, onBack = toHome)
        SettingsPage.Translate -> LiveTranslateSettingsScreen(onBack = toHome)
        SettingsPage.Notifications -> NotificationsScreen(status, onFix = ::fix, onBack = back)
        SettingsPage.DuringWork -> DuringWorkScreen(
            keepScreenOn, onKeepScreenOn = { flags.setKeepScreenOn(it); keepScreenOn = it },
            muteTarget, onMuteTarget = { flags.setMuteTarget(it); muteTarget = it },
            parallel, onParallelMax = { flags.setParallelMax(it); parallelMax = it }, onBack = toHome,
            autonomous = autonomous, onAutonomous = onAutonomous,
            operatingPace = operatingPace, onOperatingPace = { flags.setOperatingPace(it); operatingPace = it },
            humanPaceApps = humanPaceApps,
            onHumanPaceApps = { flags.setHumanPaceApps(it); humanPaceApps = it },
            humanPaceScoped = humanPaceScoped,
            onHumanPaceScoped = { flags.setHumanPaceScoped(it); humanPaceScoped = it },
            stepLimit = stepLimit, onStepLimit = { flags.setTaskStepLimit(it); stepLimit = it },
            tokenBudget = tokenBudget, onTokenBudget = { flags.setTaskTokenBudget(it); tokenBudget = it },
            selfConfig = selfConfig, onSelfConfig = { flags.setSelfConfig(it); selfConfig = it },
            degradedScreen = degradedScreen, onDegradedScreen = { flags.setDegradedScreen(it); degradedScreen = it },
            selfOperate = selfOperate, onSelfOperate = { flags.setSelfOperate(it); selfOperate = it },
            pipOperate = pipOperate, onPipOperate = { flags.setPipOperate(it); pipOperate = it },
            externalSchedule = externalSchedule, onExternalSchedule = { flags.setExternalSchedule(it); externalSchedule = it },
        )
        SettingsPage.Language -> LanguageScreen(language, onLanguage = { AppLanguage.set(context, it) }, onBack = toHome)
        SettingsPage.Recommendations -> RecommendedTasksScreen(recommendedTasks, onBack = toHome)
        SettingsPage.Capsule -> CapsuleScreen(
            capsuleMode, onMode = {
                flags.setCapsuleMode(it)
                if (CapsuleSetup.needsAccessibility(it, accessibilityOn)) onFix(Fix.OpenAccessibility)
            }, onBack = toHome,
            idleOpacity = capsuleIdleOpacity,
            onIdleOpacity = { flags.setCapsuleIdleOpacity(it); capsuleIdleOpacity = it },
            cardScale = capsuleCardScale,
            onCardScale = { flags.setCapsuleCardScale(it); capsuleCardScale = it },
        )
        SettingsPage.Sandbox -> SandboxScreen(onBack = toAdvanced)
        SettingsPage.Recovery -> RecoveryScreen(onBack = toAdvanced, onOpenSelfCheck = { page = SettingsPage.SelfCheck })
        SettingsPage.SelfCheck -> SelfCheckScreen(status, onBack = back)
        SettingsPage.ComputerAccess -> McpScreen(mcp, onBack = toAdvanced)
        SettingsPage.McpServers -> mcpServers?.let { McpServersScreen(it, onBack = toAdvanced) }
        SettingsPage.Root -> RootScreen(helperRow = status.sdkInt >= Prerequisites.MIN_SDK, onBack = toAdvanced)
        SettingsPage.Developer -> DeveloperOptionsScreen(
            speed, onSpeed = { flags.setSpeed(it); speed = it }, onBack = toAdvanced,
            grounding = visionConfig?.let { GroundingSetting(it.model, it.capabilities.groundingVerified) },
            onGrounding = { verified -> scope.launch { withContext(Dispatchers.IO) { store.setVisionGroundingVerified(verified) } } },
            onOpenRunStats = { page = SettingsPage.RunStats },
            onOpenDiagnostics = { page = SettingsPage.Diagnostics },
            onOpenProactive = { page = SettingsPage.Proactive },
        )
        SettingsPage.RunStats -> RunStatsScreen(remember { RunStore(context).metrics }, onBack = back)
        SettingsPage.Proactive -> com.wangzan101.mika.proactive.ProactiveScreen(onBack = back)
        SettingsPage.Diagnostics -> DiagnosticsScreen(onBack = back)
        SettingsPage.Macro -> MacroScreen(onBack = back)
        SettingsPage.Douyin -> DouyinScreen(onBack = back)
    }

    if (editingProxy) NetProxyDialog(
        initial = proxy.orEmpty(),
        onDismiss = { editingProxy = false },
        onSave = { v ->
            scope.launch {
                withContext(Dispatchers.IO) { proxies.set(v) }
                proxy = v.trim()
                editingProxy = false
            }
        },
    )

    if (editingSearch) WebSearchDialog(
        initial = webSearch ?: WebSearchConfig(),
        onDismiss = { editingSearch = false },
        onSave = { config ->
            scope.launch {
                withContext(Dispatchers.IO) { searchSettings.set(config) }
                webSearch = searchSettings.get()
                editingSearch = false
            }
        },
    )

    explaining?.let { p ->
        val e = StatusCopy.explain(p, androidRelease)
        MikaDialog(
            onDismissRequest = { explaining = null },
            title = { Text(e.title) },
            text = {
                Column {
                    Text(e.body)
                    e.secondaryAction?.let { (label, destination) ->
                        TextButton(onClick = {
                            explaining = null
                            fix(destination)
                        }) { Text(label) }
                    }
                }
            },
            confirmButton = {
                if (e.action != null && e.fix != null) {
                    TextButton({ explaining = null; fix(e.fix) }) { Text(e.action) }
                } else {
                    TextButton({ explaining = null }) { Text(stringResource(R.string.ok_got_it)) }
                }
            },
            dismissButton = if (e.fix != null) ({ TextButton({ explaining = null }) { Text(stringResource(R.string.cancel)) } }) else null,
        )
    }

    if (confirmingQuit) {
        AlertDialog(
            onDismissRequest = { confirmingQuit = false },
            title = { Text(stringResource(R.string.quit_title)) },
            text = { Text(stringResource(R.string.quit_confirm_body)) },
            confirmButton = {
                TextButton({ confirmingQuit = false; com.wangzan101.mika.quit.MikaQuit.quit(context) }) {
                    Text(stringResource(R.string.quit_confirm_action), color = MikaTheme.colors.bad)
                }
            },
            dismissButton = { TextButton({ confirmingQuit = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    if (editingAutoArchive) {
        AutoArchiveDialog(
            current = autoArchiveDays,
            onPick = { days ->
                flags.setAutoArchiveDays(days)
                autoArchiveDays = days
                editingAutoArchive = false
                // 选完马上按新设置跑一次,老对话立刻进归档
                (context.applicationContext as com.wangzan101.mika.MikaApp).autoArchiveNow()
            },
            onDismiss = { editingAutoArchive = false },
        )
    }
}

/** 不带状态的设置首页,便于测试。首页只列常用入口,高级能力统一从 [onOpenAdvanced] 进入。 */
@Composable
fun SettingsContent(
    status: SystemStatus,
    androidRelease: String,
    /** 当前主模型的名字;没有可用的主模型时为空。 */
    mainModel: String?,
    onBack: () -> Unit,
    onProblem: (Problem) -> Unit,
    onOpenModels: () -> Unit,
    onOpenPresets: () -> Unit = {},
    onOpenPhoneOps: () -> Unit = {},
    onOpenCalls: () -> Unit = {},
    onOpenTranslate: () -> Unit = {},
    wechatState: WechatConnectionState = WechatConnectionState.NeedsBinding,
    wechatBound: Boolean = false,
    onOpenWechat: () -> Unit = {},
    onOpenAppAccess: () -> Unit = {},
    onOpenDuringWork: () -> Unit = {},
    /** 悬浮胶囊此刻的选择,写在「悬浮胶囊」一行的右边。 */
    capsuleMode: CapsuleMode = CapsuleMode.DEFAULT,
onOpenCapsule: () -> Unit = {},
onOpenNotifications: () -> Unit = {},
onOpenReminderVoice: () -> Unit = {},
    /** 此刻选的界面语言,写在「语言与外观」一行的右边。 */
    language: AppLanguage = AppLanguage.System,
    onOpenLanguage: () -> Unit = {},
    onOpenMemory: (() -> Unit)? = null,
    callsEnabled: Boolean? = null,
    onOpenRecommendations: () -> Unit = {},
    onOpenPlans: () -> Unit = {},
    onOpenAdvanced: () -> Unit = {},
    versionName: String = "",
    updateVersion: String? = null,
    onOpenAbout: () -> Unit = {},
    personalStart: Boolean = false,
    onPersonalStart: ((Boolean) -> Unit)? = null,
    /** ACS-10 管理员版：默认关闭，关闭时首页不显示无线/USB 助手连接提醒。 */
    wirelessDebugging: Boolean = false,
    onWirelessDebugging: ((Boolean) -> Unit)? = null,
    /** 自动归档:多久没有新消息的对话自动归档;0 表示关闭。 */
    autoArchiveDays: Int = 0,
    onOpenAutoArchive: () -> Unit = {},
) {
    val permissionContext = LocalContext.current
    var permissionTick by remember { mutableIntStateOf(0) }
    val permissionEntries = remember(permissionTick) {
        PluginPermissions.entries(permissionContext)
    }
    val degradedScreen = FeatureFlags.get(LocalContext.current).degradedScreen()
    val check = Prerequisites.check(status, hasMainModel = mainModel != null, degradedScreen = degradedScreen)
    PageScaffold(stringResource(R.string.settings_title), onBack) {
        StatusSummary(
            check, onProblem, onOpenNotifications = onOpenNotifications,
            callsEnabled = callsEnabled,
            phoneOpsReady = status.sdkInt >= Prerequisites.MIN_SDK && status.accessibility == AccessibilityState.On &&
                (status.builtinShell == BuiltinShellStatus.Running || degradedScreen || !status.wifiAvailable),
            wechatConnected = wechatState == WechatConnectionState.Connected,
        )

        // 搜索:只在三组内过滤;标题先转成文字,再按标题/副标题/别名匹配
        var settingsQuery by remember { mutableStateOf("") }
        val q = settingsQuery.trim()
        fun hit(vararg texts: String): Boolean =
            q.isEmpty() || texts.any { it.contains(q, ignoreCase = true) }

        val tCalls = stringResource(R.string.calls_title)
        val tPhoneOps = stringResource(R.string.settings_phone_ops)
        val tWirelessDebugging = "无线调试"
        val tDuringWork = stringResource(R.string.settings_during_work)
        val tCapsule = CapsuleSettingsCopy.TITLE
        val tLanguage = stringResource(R.string.settings_language_appearance)
        val tPersonalStart = stringResource(R.string.settings_personal_start)
        val tModel = stringResource(R.string.settings_model)
val tWechat = stringResource(R.string.wechat_title)
val tNotif = StatusCopy.NOTIFICATIONS
val tReminder = stringResource(R.string.reminder_voice_channel)
        val tMemory = stringResource(R.string.settings_memory_data)
        val tArchive = stringResource(R.string.settings_auto_archive)
        val tAppAccess = stringResource(R.string.appaccess_title)
        val tRecommend = stringResource(R.string.recommendations_title)
        val tAdvanced = stringResource(R.string.settings_advanced)
        val tAbout = stringResource(R.string.settings_about)
        val tPresets = "预设与创造模式"
        // 我的数据 / 其他 也纳入搜索:搜「记忆」「归档」「推荐」都能命中
        val dataShown = hit(tMemory, *SettingsSearchAliases.MEMORY) || hit(tArchive, *SettingsSearchAliases.ARCHIVE) || hit(tAppAccess, *SettingsSearchAliases.APP_ACCESS)
val otherShown = hit(tRecommend, *SettingsSearchAliases.RECOMMENDATIONS) || hit(tAdvanced, *SettingsSearchAliases.ADVANCED) || hit(tAbout, *SettingsSearchAliases.ABOUT)
        val reminderShown = hit(tReminder, *SettingsSearchAliases.REMINDER_VOICE)
        val presetsShown = hit(tPresets, "预设", "preset", "creator")
        // 用和行内一致的判定(含别名),否则别名命中时还会误报「没有匹配」
        val anyShown = listOf(
            hit(tCalls, *SettingsSearchAliases.CALLS),
            hit(tPhoneOps, *SettingsSearchAliases.PHONE_OPS),
            hit(tWirelessDebugging, "无线", "wireless", "adb"),
            hit(tDuringWork, *SettingsSearchAliases.DURING_WORK),
            hit(tCapsule, *SettingsSearchAliases.CAPSULE),
            hit(tLanguage, *SettingsSearchAliases.LANGUAGE),
            hit(tPersonalStart, *SettingsSearchAliases.PERSONAL_START),
            hit(tModel, *SettingsSearchAliases.MODEL),
            presetsShown,
            hit(tWechat, *SettingsSearchAliases.WECHAT),
hit(tNotif, *SettingsSearchAliases.NOTIFICATIONS),
reminderShown,
dataShown, otherShown,
        ).any { it }

        SearchField(settingsQuery, { settingsQuery = it }, stringResource(R.string.sweep_ui_settings_search_hint), Modifier.testTag("settings-search"))
        if (!anyShown) {
            Text(stringResource(R.string.sweep_ui_settings_search_empty, settingsQuery), fontSize = 13.sp, color = MikaTheme.colors.ink3,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
        }

        // 组内一行都没命中时,组名也不显示
        val aiShown = hit(tCalls, *SettingsSearchAliases.CALLS) || hit(tPhoneOps, *SettingsSearchAliases.PHONE_OPS) ||
            hit(tWirelessDebugging, "无线", "wireless", "adb") || hit(tDuringWork, *SettingsSearchAliases.DURING_WORK)
        val handyShown = hit(tCapsule, *SettingsSearchAliases.CAPSULE) || hit(tLanguage, *SettingsSearchAliases.LANGUAGE) || hit(tPersonalStart, *SettingsSearchAliases.PERSONAL_START)
val connShown = hit(tModel, *SettingsSearchAliases.MODEL) || hit(tWechat, *SettingsSearchAliases.WECHAT) ||
hit(tNotif, *SettingsSearchAliases.NOTIFICATIONS) || reminderShown
        // 三组按「我想干什么」排,不按模块名排;AI 接打电话是核心能力,放第一行
        // 自检卡:搜索时藏起来,免得挡结果
        if (q.isEmpty()) {
            SelfCheckCard(
                status = status,
                mainModel = mainModel,
                wechatBound = wechatBound,
onOpenPhoneOps = onOpenPhoneOps,
onOpenNotifications = onOpenNotifications,
onOpenReminderVoice = onOpenReminderVoice,
                onOpenModels = onOpenModels,
                onOpenPlans = onOpenPlans,
                onOpenWechat = onOpenWechat,
            )
            SetupOrderCard(
                status = status,
                mainModel = mainModel,
                wechatState = wechatState,
                wechatBound = wechatBound,
                callsEnabled = callsEnabled,
                onOpenModels = onOpenModels,
                onOpenPhoneOps = onOpenPhoneOps,
                onOpenNotifications = onOpenNotifications,
                onOpenPlans = onOpenPlans,
                onOpenWechat = onOpenWechat,
            )
        }
        if (aiShown) GroupLabel(stringResource(R.string.settings_group_ai))
        GroupCard {
            if (hit(tCalls, *SettingsSearchAliases.CALLS)) {
                ListRow(MikaIcons.Phone, tCalls, stringResource(R.string.calls_entry_sub), first = true, onClick = onOpenCalls) {
                    // 彩色胶囊只表示健康;开关状态用灰字值
                    callsEnabled?.let { RowValue(if (it) stringResource(R.string.status_state_on) else stringResource(R.string.status_state_off)) }
                    RowChevron()
                }
            }
            // 语音同传：面对面翻译 + 看外语视频的同传字幕（不占界面时走悬浮字幕）
            ListRow(MikaIcons.Mic, "语音同传", "面对面翻译、看外语视频的同传字幕", onClick = onOpenTranslate) {
                RowChevron()
            }
            // 没有无线调试时还能走"无 ADB 模式"(无障碍直接操作主屏),这条也算可用
            val a11yLiveNow = status.accessibility == AccessibilityState.On ||
                accessibilityReady()
            val phoneOpsReady = status.sdkInt >= Prerequisites.MIN_SDK && (
                (status.builtinShell == BuiltinShellStatus.Running && a11yLiveNow) ||
                    ((com.wangzan101.mika.settings.FeatureFlags.get(LocalContext.current).degradedScreen() ||
                        !status.wifiAvailable) && a11yLiveNow)
                )
            if (hit(tPhoneOps, *SettingsSearchAliases.PHONE_OPS)) {
                ListRow(MikaIcons.Phone, tPhoneOps, stringResource(R.string.settings_phone_ops_sub), onClick = onOpenPhoneOps) {
                    PhoneOpsPill(status)
                    // 没通时行内直接给动作,不用点进子页才知道要补什么
                    if (!phoneOpsReady && status.sdkInt >= Prerequisites.MIN_SDK) {
                        TextButton(onClick = onOpenPhoneOps) {
                            Text(stringResource(R.string.settings_fix_row), fontSize = 13.sp)
                        }
                    }
                    RowChevron()
                }
            }
            if (BuildConfig.ADMIN_ALL_ACCESS && !BuildConfig.DIALER_MODE) {
                onWirelessDebugging?.let { change ->
                    if (hit(tWirelessDebugging, "无线", "wireless", "adb")) {
                        ListRow(
                            MikaIcons.Phone,
                            tWirelessDebugging,
                            "默认关闭；打开后首页显示无线调试 / USB 助手连接卡片",
                        ) {
                            MikaSwitch(
                                wirelessDebugging,
                                change,
                                Modifier.semantics { contentDescription = tWirelessDebugging },
                            )
                        }
                    }
                }
            }
            if (hit(tDuringWork, *SettingsSearchAliases.DURING_WORK)) {
                ListRow(MikaIcons.Moon, tDuringWork, stringResource(R.string.settings_during_work_sub), onClick = onOpenDuringWork) { RowChevron() }
            }
        }

        if (handyShown) GroupLabel(stringResource(R.string.sweep_ui_settings_group_handy))
        GroupCard {
            if (hit(tCapsule, *SettingsSearchAliases.CAPSULE)) {
                ListRow(MikaIcons.Message, tCapsule, CapsuleSettingsCopy.SUBTITLE, first = true, onClick = onOpenCapsule) {
                    RowValue(CapsuleSettingsCopy.label(capsuleMode))
                    RowChevron()
                }
            }
            if (hit(tLanguage, *SettingsSearchAliases.LANGUAGE)) {
                ListRow(MikaIcons.Globe, tLanguage, stringResource(R.string.settings_language_sub), onClick = onOpenLanguage) {
                    RowValue(languageLabel(language))
                    RowChevron()
                }
            }
            onPersonalStart?.let { change ->
                if (hit(tPersonalStart, *SettingsSearchAliases.PERSONAL_START)) {
                    ListRow(MikaIcons.Spark, tPersonalStart, stringResource(R.string.settings_personal_start_sub)) {
                        MikaSwitch(personalStart, change, Modifier.semantics { contentDescription = tPersonalStart })
                    }
                }
            }
        }

        if (connShown) GroupLabel(stringResource(R.string.settings_group_connect))
        GroupCard {
            if (presetsShown) {
                ListRow(MikaIcons.Star, tPresets, "管理预设与 Creator mode", first = true, onClick = onOpenPresets) {
                    RowChevron()
                }
            }
            if (hit(tModel, *SettingsSearchAliases.MODEL)) {
                ListRow(MikaIcons.Spark, tModel, stringResource(R.string.settings_model_sub), first = !presetsShown, onClick = onOpenModels) {
                    RowValue(mainModel ?: stringResource(R.string.settings_not_set))
                    RowChevron()
                }
                // 1.57:接地命中率(进程内),看图模型灵不灵一眼能看出来
                val grounding = com.wangzan101.mika.core.vision.GroundingStats.counts.collectAsState().value
                if (grounding.attempts > 0) {
                    ListRow(
                        null,
                        stringResource(R.string.sweep_ui_settings_grounding_title),
                        stringResource(
                            R.string.sweep_ui_settings_grounding_sub,
                            grounding.hits, grounding.attempts, grounding.bySight,
                        ),
                    )
                }
            }
            if (hit(tWechat, *SettingsSearchAliases.WECHAT)) {
                ListRow(MikaIcons.Chats, tWechat, stringResource(R.string.wechat_settings_sub), onClick = onOpenWechat) {
                    WechatEntryStatus(wechatState, wechatBound)
                    RowChevron()
                }
            }
            val (notifText, notifTone) = StatusCopy.notificationSummary(status.notificationOverview().summary)
if (hit(tNotif, *SettingsSearchAliases.NOTIFICATIONS)) {
ListRow(MikaIcons.Bell, tNotif, stringResource(R.string.settings_notif_sub), onClick = onOpenNotifications) {
RowValue(notifText, notifTone)
RowChevron()
}
}
if (reminderShown) {
ListRow(
MikaIcons.Mic,
tReminder,
stringResource(R.string.settings_reminder_voice_sub),
onClick = onOpenReminderVoice,
) { RowChevron() }
}
}

        if (dataShown) GroupLabel(stringResource(R.string.settings_privacy))
        GroupCard {
            onOpenMemory?.let {
                if (hit(tMemory, *SettingsSearchAliases.MEMORY)) {
                    ListRow(MikaIcons.Heart, tMemory, stringResource(R.string.settings_memory_sub), first = true, onClick = it) { RowChevron() }
                }
            }
            if (hit(tArchive, *SettingsSearchAliases.ARCHIVE)) ListRow(
                MikaIcons.Archive,
                stringResource(R.string.settings_auto_archive),
                stringResource(R.string.settings_auto_archive_sub),
                first = onOpenMemory == null,
                onClick = onOpenAutoArchive,
            ) {
                RowValue(
                    if (autoArchiveDays <= 0) stringResource(R.string.status_state_off)
                    else pluralStringResource(R.plurals.settings_auto_archive_days, autoArchiveDays, autoArchiveDays),
                )
                RowChevron()
            }
            if (hit(tAppAccess, *SettingsSearchAliases.APP_ACCESS)) {
                ListRow(MikaIcons.Shield, tAppAccess, stringResource(R.string.appaccess_row_sub), onClick = onOpenAppAccess) { RowChevron() }
            }
        }

        if (otherShown) GroupLabel(stringResource(R.string.settings_other))
        GroupCard {
            if (hit(tRecommend, *SettingsSearchAliases.RECOMMENDATIONS)) {
                ListRow(MikaIcons.Message, tRecommend, stringResource(R.string.sweep_ui_settings_recommend_sub), first = true, onClick = onOpenRecommendations) { RowChevron() }
            }
            if (hit(tAdvanced, *SettingsSearchAliases.ADVANCED)) {
                ListRow(MikaIcons.Wrench, tAdvanced, stringResource(R.string.settings_advanced_sub), onClick = onOpenAdvanced) { RowChevron() }
            }
        }
        if (permissionEntries.isNotEmpty()) {
            GroupLabel("插件权限")
            GroupCard {
                permissionEntries.forEachIndexed { index, entry ->
                    ListRow(
                        MikaIcons.Shield,
                        "${entry.pluginName} · ${entry.permission}",
                        if (entry.granted) "已授权 · 点击撤销" else "未授权 · 点击授权",
                        first = index == 0,
                        onClick = {
                            PluginPermissions.setGranted(
                                permissionContext, entry.pluginId, entry.permission, !entry.granted,
                            )
                            permissionTick++
                        },
                    ) {
                        RowChevron()
                    }
                }
            }
        }
        var backupStatus by remember { mutableStateOf("") }
        var backupPassword by remember { mutableStateOf("") }
        var backupPreview by remember { mutableStateOf<BackupActions.Preview?>(null) }
        var confirmRestore by remember { mutableStateOf(false) }
        val backupScope = rememberCoroutineScope()
        GroupLabel("备份与恢复")
        GroupCard {
            OutlinedTextField(
                value = backupPassword,
                onValueChange = { backupPassword = it },
                label = { Text("备份密码（可选，AES-256-GCM）") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ListRow(
                MikaIcons.Archive,
                "创建备份",
                backupStatus.ifBlank { "保存到 /workspace/ACS-backup.acs" },
                first = true,
                onClick = {
                    backupScope.launch {
                        backupStatus = BackupActions.run(permissionContext, "create", backupPassword)
                    }
                },
            ) { RowChevron() }
            ListRow(
                MikaIcons.Archive,
                "查看备份",
                backupStatus.ifBlank { "预览备份内容，不会修改数据" },
                onClick = {
                    backupScope.launch {
                        val out = BackupActions.run(permissionContext, "preview", backupPassword)
                        backupStatus = out
                        backupPreview = BackupActions.parsePreview(out)
                    }
                },
            ) { RowChevron() }
            ListRow(
                MikaIcons.Archive,
                "恢复备份",
                "会覆盖插件和预设，按钮即确认恢复",
                onClick = {
                    confirmRestore = true
                },
            ) { RowChevron() }
        }
        backupPreview?.let { preview ->
            AlertDialog(
                onDismissRequest = { backupPreview = null },
                title = { Text("备份差异预览") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("条目：${preview.count}，加密：${preview.cipher}，未变：${preview.unchanged}")
                        if (preview.added.isNotEmpty()) Text("备份新增（${preview.added.size}）：\n" + preview.added.take(20).joinToString("\n") + if (preview.added.size > 20) "\n… 还有 ${preview.added.size - 20} 项" else "")
                        if (preview.missing.isNotEmpty()) Text("备份缺失（${preview.missing.size}）：\n" + preview.missing.take(20).joinToString("\n") + if (preview.missing.size > 20) "\n… 还有 ${preview.missing.size - 20} 项" else "")
                        if (preview.changed.isNotEmpty()) Text("将覆盖修改（${preview.changed.size}）：\n" + preview.changed.take(20).joinToString("\n") + if (preview.changed.size > 20) "\n… 还有 ${preview.changed.size - 20} 项" else "")
                        if (preview.added.isEmpty() && preview.missing.isEmpty() && preview.changed.isEmpty()) {
                            Text("当前线上内容与备份一致。")
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { backupPreview = null }) { Text("关闭") } },
            )
        }
        if (confirmRestore) {
            AlertDialog(
                onDismissRequest = { confirmRestore = false },
                title = { Text("确认恢复备份") },
                text = { Text("将覆盖 /opt/mika/plugins 和 /opt/mika/presets。此操作不可撤销。") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmRestore = false
                        backupScope.launch {
                            val restored = BackupActions.run(permissionContext, "restore", backupPassword)
                            backupStatus = restored
                            com.wangzan101.mika.task.RecoveryAudit.append(
                                permissionContext, "backup restore: " + restored.take(160),
                            )
                            val refreshed = BackupActions.run(permissionContext, "preview", backupPassword)
                            backupStatus = refreshed
                            backupPreview = BackupActions.parsePreview(refreshed)
                        }
                    }) { Text("确认恢复") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRestore = false }) { Text("取消") }
                },
            )
        }
        val pluginSettings = PluginUiFiles.list(LocalContext.current).filter { it.slot == "settings.sections" }
        if (pluginSettings.isNotEmpty()) {
            GroupLabel("插件")
            GroupCard {
                pluginSettings.forEachIndexed { index, item ->
                    ListRow(MikaIcons.Spark, item.title, item.subtitle, first = index == 0)
                }
            }
        }
        GroupCard {
            if (hit(tAbout, *SettingsSearchAliases.ABOUT)) ListRow(MikaIcons.Info, tAbout, first = true, onClick = onOpenAbout) {
                TrailingValue(AboutCopy.settingsValue(updateVersion, versionName))
                RowChevron()
            }
        }
    }
}

/** 一条探测结果:分区名、给人看的摘要,以及这一项到底通不通。成败只看 [reachable],不看文案。 */
private data class ProbeLine(val label: String, val summary: String, val reachable: Boolean)

/** 高级与其他:网络与连接、维护、开发者三组;各能力仍使用原来的完整子页。 */
@Composable
fun PresetSettingsContent(
    presets: List<PresetOption>,
    selectedPreset: String?,
    creatorMode: Boolean,
    onRefreshPresets: () -> Unit,
    onSelectPreset: (String?) -> Unit,
    onSetPresetEnabled: (String, Boolean) -> Unit,
    onCreatorMode: (Boolean) -> Unit,
    onStartCreator: () -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var editor by remember { mutableStateOf<PresetOption?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PresetOption?>(null) }
    LaunchedEffect(Unit) { onRefreshPresets() }
    PageScaffold("预设与创造模式", onBack) {
        GroupLabel("Creator mode")
        GroupCard {
            ListRow(
                MikaIcons.Spark, "Creator mode", "开启后新消息会自动带上创造模式意图",
                first = true, onClick = { onCreatorMode(!creatorMode) },
            ) {
                RowValue(if (creatorMode) "已开启" else "已关闭")
                RowChevron()
            }
            ListRow(
                MikaIcons.Spark, "创建 Workflow", "打开对话并进入 Creator mode",
                onClick = onStartCreator,
            ) { RowChevron() }
        }
        GroupLabel("预设")
        GroupCard {
            ListRow(
                MikaIcons.Star, "新建预设", "创建可复用的提示词、工具与关联配置",
                first = true, onClick = { creating = true },
            ) { RowChevron() }
            if (presets.isEmpty()) {
                Text("暂无预设；可在 Creator mode 中登记。", Modifier.padding(16.dp))
            }
            presets.forEachIndexed { index, preset ->
                val links = buildList {
                    if (preset.linkedWorkflows.isNotEmpty()) add("Workflow: " + preset.linkedWorkflows.joinToString(", "))
                    if (preset.linkedPlugins.isNotEmpty()) add("插件: " + preset.linkedPlugins.joinToString(", "))
                }.joinToString(" · ")
                ListRow(
                    MikaIcons.Star, preset.name, links.ifBlank { null },
                    first = false,
                    onClick = { onSelectPreset(if (selectedPreset == preset.id) null else preset.id) },
                ) {
                    if (selectedPreset == preset.id) RowValue("当前")
                    Column(horizontalAlignment = Alignment.End) {
                        MikaSwitch(preset.enabled, { onSetPresetEnabled(preset.id, it) })
                        Row {
                            TextButton(onClick = { editor = preset }) { Text("编辑", fontSize = 12.sp) }
                            TextButton(onClick = { deleting = preset }) { Text("删除", fontSize = 12.sp) }
                        }
                    }
                }
            }
        }
    }
    if (creating || editor != null) {
        PresetEditorDialog(
            initial = editor,
            onDismiss = { creating = false; editor = null },
            onSave = {
                creating = false; editor = null
                onRefreshPresets()
            },
        )
    }
    deleting?.let { preset ->
        MikaDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除预设") },
            text = { Text("确定删除「${preset.name}」？关联的 Workflow 和插件不会被删除。") },
            confirmButton = {
                TextButton(onClick = {
                    PresetFiles.delete(context, preset.id)
                    deleting = null
                    onRefreshPresets()
                }) { Text("删除") }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun PresetEditorDialog(
    initial: PresetOption?,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    val context = LocalContext.current
    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var prompt by remember(initial) { mutableStateOf(initial?.systemPrompt.orEmpty()) }
    var tools by remember(initial) { mutableStateOf(initial?.allowedTools?.joinToString(", ").orEmpty()) }
    var plugins by remember(initial) { mutableStateOf(initial?.linkedPlugins?.joinToString(", ").orEmpty()) }
    var workflows by remember(initial) { mutableStateOf(initial?.linkedWorkflows?.joinToString(", ").orEmpty()) }
    fun split(value: String) = value.split(',', '\n').map(String::trim).filter(String::isNotEmpty)
    MikaDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新建预设" else "编辑预设") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true)
                OutlinedTextField(prompt, { prompt = it }, label = { Text("系统提示词") }, minLines = 3)
                OutlinedTextField(tools, { tools = it }, label = { Text("允许工具（逗号分隔）") })
                OutlinedTextField(plugins, { plugins = it }, label = { Text("关联插件（逗号分隔）") })
                OutlinedTextField(workflows, { workflows = it }, label = { Text("关联 Workflow（逗号分隔）") })
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    val id = initial?.id ?: ("preset-" + System.currentTimeMillis().toString(36))
                    val ok = PresetFiles.save(
                        context, id, name, prompt,
                        allowedTools = split(tools),
                        linkedPlugins = split(plugins),
                        linkedWorkflows = split(workflows),
                        enabled = initial?.enabled ?: true,
                        isDefault = initial?.isDefault ?: false,
                        composeHost = initial?.composeHost ?: false,
                    )
                    if (ok) onSave()
                },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun AdvancedSettingsContent(
    onBack: () -> Unit,
    proxy: String? = null,
    proxyNote: String? = null,
    onOpenProxy: () -> Unit = {},
    onClearProxy: () -> Unit = {},
    /** 主模型的地址:用来测「模型服务」通不通。 */
    modelBaseUrl: String? = null,
    webSearch: WebSearchConfig? = null,
    onOpenWebSearch: () -> Unit = {},
    sandbox: SandboxStatus? = null,
    onOpenSandbox: () -> Unit = {},
    showRecovery: Boolean = true,
    onOpenRecovery: () -> Unit = {},
    computerAccess: Boolean? = null,
    onOpenComputerAccess: () -> Unit = {},
    mcpServersCount: Int? = null,
    onOpenMcpServers: () -> Unit = {},
    showRoot: Boolean = false,
    rootCommands: Boolean = false,
    onOpenRoot: () -> Unit = {},
    showDeveloper: Boolean = false,
    onOpenDeveloper: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
    onOpenMacro: () -> Unit = {},
    onOpenDouyin: () -> Unit = {},
    onQuit: () -> Unit = {},
) {
    PageScaffold(stringResource(R.string.settings_advanced), onBack) {
        val sandboxRow = sandbox?.takeIf { it !is SandboxStatus.Unsupported }
        if (proxy != null || webSearch != null || sandboxRow != null || computerAccess != null || mcpServersCount != null || showRoot) {
        // 结论卡:先回答「通不通」,再让人改设置
        var probing by remember { mutableStateOf(false) }
        var probeLines by remember { mutableStateOf<List<ProbeLine>?>(null) }
        // 结论看结构化结果,不再靠文案里有没有"秒"(翻译后会失效)
        var probeOk by remember { mutableStateOf(true) }
        // 最近几次失败的时间点:5 分钟内两次就给个主动提示
        var failureTimes by remember { mutableStateOf<List<Long>>(emptyList()) }
        val probeScope = rememberCoroutineScope()
        val probeContext = LocalContext.current
        // 分区名只用来显示;「哪一项失败」看每条记录里的 reachable,不再从文案里猜
        val probeModelsLabel = stringResource(R.string.ui_misc_probe_models)
        val probeSearchLabel = stringResource(R.string.ui_misc_probe_web_search)
        val probeUpdateLabel = stringResource(R.string.ui_misc_probe_update)
        val probeSearchOff = stringResource(R.string.ui_misc_probe_search_off)
        val probeSearchIncomplete = stringResource(R.string.ui_misc_probe_search_incomplete)
        // 探测逻辑抽成函数:首次测量与「关掉代理再测一次」共用
        val runProbe: () -> Unit = {
            probing = true
            probeScope.launch {
                val lines = mutableListOf<ProbeLine>()
                var ok = true
                modelBaseUrl?.takeIf { it.isNotBlank() }?.let { base ->
                    // 模型服务只要连得上就算通(401/403 也说明网络到了)
                    val r = com.wangzan101.mika.net.NetworkProbe.head(base) { it in 100..499 }
                    lines += ProbeLine(probeModelsLabel, com.wangzan101.mika.net.ProbeResult.summary(r), r.reachable)
                    if (!r.reachable) ok = false
                }
                val searchSettings = com.wangzan101.mika.settings.WebSearchSettings.get(probeContext)
                val searchConfig = runCatching { searchSettings.get() }.getOrNull()
                val searchService = runCatching { searchSettings.service() }.getOrNull()
                when {
                    searchService != null -> {
                        val s = com.wangzan101.mika.net.SearchProbe.run(searchService)
                        lines += ProbeLine(probeSearchLabel, com.wangzan101.mika.net.ProbeResult.summary(s), s.reachable)
                        if (!s.reachable) ok = false
                    }
                    // 没配好搜索就没有「通」这回事:记成没通,与旧文案判定(未启用/没填完整都算失败)一致
                    searchConfig?.enabled != true -> lines += ProbeLine(probeSearchLabel, probeSearchOff, false)
                    else -> lines += ProbeLine(probeSearchLabel, probeSearchIncomplete, false)
                }
                // GitHub 的 release 接口不认 HEAD(会回 404),用 GET 只取状态码
                val d = com.wangzan101.mika.net.NetworkProbe.head(
                    com.wangzan101.mika.about.MikaLinks.LATEST_RELEASE_API,
                    method = "GET",
                    accept = { it in 200..399 || it == 403 || it == 404 },
                )
                lines += ProbeLine(probeUpdateLabel, com.wangzan101.mika.net.ProbeResult.summary(d), d.reachable)
                if (!d.reachable) ok = false
                probeLines = lines
                probing = false
            }
        }
        val allOk = probeLines?.let { probeOk } ?: true
        GroupCard(Modifier.testTag("net-conclusion")) {
            ListRow(
                MikaIcons.Globe,
                when {
                    probeLines == null -> stringResource(R.string.ui_misc_net_state_unknown)
                    allOk -> stringResource(R.string.ui_misc_net_state_ok)
                    else -> stringResource(R.string.ui_misc_net_state_bad)
                },
                probeLines?.joinToString(" · ") { it.label + " " + it.summary }
                    ?: stringResource(R.string.ui_misc_net_hint_idle),
                first = true,
            ) {
                TextButton(
                    onClick = { runProbe() },
                    enabled = !probing,
                    modifier = Modifier.testTag("net-probe"),
                ) {
                    Text(
                        if (probing) stringResource(R.string.ui_misc_net_probing) else stringResource(R.string.ui_misc_net_probe),
                        fontSize = 14.sp,
                    )
                }
            }
            // 有失败就给下一步:配了代理就建议先关掉,没配且是搜索失败就直接去改搜索设置
            val recentFailures = failureTimes.count { System.currentTimeMillis() - it <= 5 * 60_000L }
            if (recentFailures >= 2) {
                NetProbeRetryRow(
                    stringResource(R.string.ui_misc_net_repeat_fail),
                    if (proxy?.isNotBlank() == true) stringResource(R.string.ui_misc_net_turn_off_proxy)
                    else stringResource(R.string.ui_misc_net_open_search_settings),
                ) {
                    if (proxy?.isNotBlank() == true) { onClearProxy(); runProbe() } else onOpenWebSearch()
                }
            }
            if (probeLines != null && !allOk) {
                // 搜索这一项通不通,看探测时记下的 reachable:文案翻译后长短不一,靠后缀"秒"会误判
                val searchFailed = probeLines?.firstOrNull { it.label == probeSearchLabel }?.reachable == false
                if (proxy?.isNotBlank() == true) {
                    NetProbeRetryRow(
                        stringResource(R.string.ui_misc_net_proxy_suspect),
                        stringResource(R.string.ui_misc_net_proxy_retry),
                    ) {
                        onClearProxy(); runProbe()
                    }
                } else if (searchFailed) {
                    NetProbeRetryRow(
                        stringResource(R.string.ui_misc_net_search_broken),
                        stringResource(R.string.ui_misc_net_open_search_settings),
                    ) {
                        onOpenWebSearch()
                    }
                }
            }
        }
            GroupLabel(stringResource(R.string.settings_connections))
            GroupCard {
                var first = true
                fun take(): Boolean = first.also { first = false }
                proxy?.let {
                    ListRow(MikaIcons.Link, NetProxyCopy.TITLE, stringResource(R.string.ui_misc_proxy_row_sub), first = take(), onClick = onOpenProxy) {
                        RowValue(NetProxyCopy.value(it))
                        // 代理坏了要能立刻关掉,不用点进子页
                        if (it.isNotBlank()) {
                            TextButton(onClick = onClearProxy, modifier = Modifier.testTag("net-proxy-off")) {
                                Text(stringResource(R.string.ui_misc_proxy_off), fontSize = 13.sp)
                            }
                        }
                        RowChevron()
                    }
                }
                webSearch?.let { config ->
                    ListRow(MikaIcons.Globe, stringResource(R.string.web_search_title), stringResource(R.string.web_search_row_sub), first = take(), onClick = onOpenWebSearch) {
                        RowValue(WebSearchCopy.value(config)); RowChevron()
                    }
                }
                if (sandboxRow != null) {
                    ListRow(MikaIcons.Terminal, stringResource(R.string.settings_sandbox), stringResource(R.string.ui_misc_sandbox_row_sub), first = take(), onClick = onOpenSandbox) {
                        RowValue(sandboxValue(sandboxRow)); RowChevron()
                    }
                }
                mcpServersCount?.let { count ->
                    ListRow(MikaIcons.Link, stringResource(R.string.mcp_servers_title), stringResource(R.string.ui_misc_mcp_row_sub), first = take(), onClick = onOpenMcpServers) {
                        RowValue(stringResource(R.string.mcp_servers_count, count)); RowChevron()
                    }
                }
                if (showRoot) {
                    ListRow(MikaIcons.Key, PhoneSetupCopy.ROOT_GROUP, PhoneSetupCopy.rootEntryLine(rootCommands), first = take(), onClick = onOpenRoot) {
                        RowChevron()
                    }
                }
            }
        }
        // 连接电脑属于调试通道,不属于「网络」
        computerAccess?.let { on ->
            GroupLabel(stringResource(R.string.ui_misc_group_debug))
            GroupCard {
                ListRow(MikaIcons.Desktop, stringResource(R.string.mcp_title), stringResource(R.string.ui_misc_computer_row_sub), first = true,
                    onClick = onOpenComputerAccess) {
                    RowValue(stringResource(if (on) R.string.status_state_on else R.string.status_state_off)); RowChevron()
                }
            }
        }
        if (showRecovery) {
            GroupLabel(stringResource(R.string.settings_maintenance))
            GroupCard {
                ListRow(MikaIcons.Wrench, stringResource(R.string.settings_recovery), first = true, onClick = onOpenRecovery) { RowChevron() }
                ListRow(MikaIcons.Spark, stringResource(R.string.macro_title), stringResource(R.string.macro_intro_sub), onClick = onOpenMacro) { RowChevron() }
                ListRow(MikaIcons.Globe, stringResource(R.string.ui_misc_douyin_title), stringResource(R.string.ui_misc_douyin_row_sub), onClick = onOpenDouyin) { RowChevron() }
                ListRow(MikaIcons.Code, stringResource(R.string.settings_diagnostics), onClick = onOpenDiagnostics) { RowChevron() }
            }
        }
        if (showDeveloper) {
            GroupLabel(stringResource(R.string.settings_developer_group))
            GroupCard {
                ListRow(MikaIcons.Code, stringResource(R.string.settings_developer), first = true, onClick = onOpenDeveloper) { RowChevron() }
            }
        }

        // 完全退出:和无障碍服务不同,它只是让 Mika 安静下来;下次打开 App 就回来
        GroupCard {
            ListRow(
                MikaIcons.Power, stringResource(R.string.quit_title), stringResource(R.string.quit_row_sub),
                first = true, titleColor = MikaTheme.colors.bad, onClick = onQuit,
            ) { RowChevron() }
        }
    }
}

/** 「手机操作」一行尾部的状态胶囊:无障碍和内置助手都就绪才是「可用」。 */
@Composable
private fun PhoneOpsPill(status: SystemStatus) {
    // 没无线调试的手机可以走"无 ADB 模式":无障碍在线 + 开关打开也算可用
    val a11yLive = status.accessibility == AccessibilityState.On ||
        accessibilityReady()
    val degradedReady = a11yLive &&
        (com.wangzan101.mika.settings.FeatureFlags.get(LocalContext.current).degradedScreen() ||
            !status.wifiAvailable)
    when {
        status.sdkInt < Prerequisites.MIN_SDK -> StatusPill(stringResource(R.string.pill_unsupported), PillTone.Neutral)
        (status.builtinShell == BuiltinShellStatus.Running && status.accessibility == AccessibilityState.On) ->
            StatusPill(stringResource(R.string.pill_available), PillTone.Ok)
        degradedReady -> StatusPill(stringResource(R.string.settings_phone_ops_degraded), PillTone.Ok)
        else -> StatusPill(stringResource(R.string.pill_needs_attention), PillTone.Warn)
    }
}

private fun sandboxValue(s: SandboxStatus): String = when (s) {
    is SandboxStatus.Ready -> tr(R.string.sandbox_ready)
    is SandboxStatus.Installing -> tr(R.string.sandbox_preparing)
    is SandboxStatus.Broken -> tr(R.string.pill_needs_attention)
    else -> tr(R.string.sandbox_not_prepared)
}

/**
 * 页面顶上的总状态:一切正常是「一切就绪」;否则变成第一个问题的提示,带修复按钮。
 * 焦点提醒改不了,只在手机操作页的「系统版本」一行里提示,不占这里。
 */
/** 开机/重装后的推荐启用顺序，按普通用户需要先解决什么排列。 */
@Composable
private fun SetupOrderCard(
    status: SystemStatus,
    mainModel: String?,
    wechatState: WechatConnectionState,
    wechatBound: Boolean,
    callsEnabled: Boolean?,
    onOpenModels: () -> Unit,
    onOpenPhoneOps: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenPlans: () -> Unit,
    onOpenWechat: () -> Unit,
) {
    GroupLabel("按顺序开启")
    GroupCard {
        ListRow(
            MikaIcons.Spark,
            "1. 配置 AI 引擎",
            if (mainModel.isNullOrBlank()) "先设置主模型，ACS 才能开始对话" else "当前：$mainModel",
            first = true, onClick = onOpenModels,
        ) { RowChevron() }
        ListRow(
            MikaIcons.Phone,
            "2. 开启手机操作",
            "授予无障碍权限，让 ACS 可以看屏幕、点按钮",
            onClick = onOpenPhoneOps,
        ) {
            PhoneOpsPill(status)
            RowChevron()
        }
        ListRow(
            MikaIcons.Bell,
            "3. 允许通知",
            "接收需要你处理、任务完成和定时提醒",
            onClick = onOpenNotifications,
        ) { RowChevron() }
        ListRow(
            MikaIcons.Clock,
            "4. 配置定时任务",
            "设置起床、睡觉等日常提醒",
            onClick = onOpenPlans,
        ) { RowChevron() }
        ListRow(
            MikaIcons.Chats,
            "5. 绑定微信（可选）",
            "绑定后可以在微信里给 ACS 安排任务",
            onClick = onOpenWechat,
        ) {
            WechatEntryStatus(wechatState, wechatBound)
            RowChevron()
        }
    }
}

@Composable
private fun StatusSummary(
    check: Prerequisites.Check,
    onProblem: (Problem) -> Unit,
    onOpenNotifications: () -> Unit,
    callsEnabled: Boolean? = null,
    phoneOpsReady: Boolean = true,
    wechatConnected: Boolean = false,
) {
    // 通知被调低不在这里出卡片:下面的「通知」一行已经标了「有 N 项不会弹出」,
    // 顶栏只在真有别的毛病时占用(没有别的毛病时也不硬说「一切就绪」)。
    val problem = check.problems.firstOrNull { it != Problem.FocusMayLeak && it !is Problem.AttentionLowered }
    val onlyLoweredNotifications = problem == null && check.problems.any { it !is Problem.FocusMayLeak }
    when {
        onlyLoweredNotifications -> Unit
        problem == null -> {
            // 一句人话说清「现在能干什么」,不让人滚到底才发现问题
            val screenLine = if (phoneOpsReady) stringResource(R.string.ui_misc_abilities_screen_ok)
            else stringResource(R.string.ui_misc_abilities_screen_bad)
            val abilities = mutableListOf(screenLine)
            if (callsEnabled == true) abilities += stringResource(R.string.ui_misc_abilities_calls_ok)
            if (callsEnabled == false) abilities += stringResource(R.string.ui_misc_abilities_calls_off)
            if (wechatConnected) abilities += stringResource(R.string.ui_misc_abilities_wechat)
            StateCard(
                MikaIcons.Check, stringResource(R.string.ui_misc_status_ai_ready), abilities.joinToString(" · "),
                TileTone.Ok, Modifier.testTag("settings-status"),
            )
        }
        else -> {
            val copy = StatusCopy.banner(problem)
            StateCard(
                MikaIcons.Exclaim, copy.title, copy.detail,
                if (problem in check.blockers) TileTone.Bad else TileTone.Warn,
                Modifier.testTag("settings-status"),
            ) {
                MikaButton(copy.link, { onProblem(problem) }, kind = ButtonKind.Tonal, size = ButtonSize.Small)
            }
        }
    }
}

/** 探测失败且配了代理时的一行:先建议关掉代理再测一次。
 *  独立成函数是为了避开本文件里同名的自定义 Row / Text 组件。 */
@Composable
private fun NetProbeRetryRow(text: String, action: String, onClick: () -> Unit) {
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Text(
            stringResource(R.string.ui_misc_net_proxy_suspect),
            fontSize = 13.sp,
            color = MikaTheme.colors.ink2,
            modifier = Modifier.weight(1f),
        )
        androidx.compose.material3.TextButton(
            onClick = onClick,
            modifier = Modifier.testTag("net-probe-without-proxy"),
        ) {
            androidx.compose.material3.Text(action, fontSize = 13.sp)
        }
    }
}
