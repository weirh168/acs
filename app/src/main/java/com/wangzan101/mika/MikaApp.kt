package com.wangzan101.mika

import com.wangzan101.mika.record.DetailedTraces
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.ResourceTexts
import com.wangzan101.mika.i18n.UiText
import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.ui.ChatCopy
import android.app.Application
import android.net.Uri
import android.util.Log
import com.wangzan101.mika.chat.AndroidBranchWorkspace
import com.wangzan101.mika.chat.AutoArchive
import com.wangzan101.mika.chat.ConversationDeleter
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.chat.SharedDraftStore
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.Attachments
import com.wangzan101.mika.ui.AttachFiles
import com.wangzan101.mika.cap.sandbox.ShareExporter
import com.wangzan101.mika.cap.web.WebFiles
import com.wangzan101.mika.cap.sandbox.RuntimePreparer
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.cap.sandbox.SkillsSync
import com.wangzan101.mika.capsule.AppForeground
import com.wangzan101.mika.capsule.CapsuleController
import com.wangzan101.mika.confirm.ConfirmationNotifier
import com.wangzan101.mika.memory.AppLearningActions
import com.wangzan101.mika.memory.MemoryRuntime
import com.wangzan101.mika.settings.ApprovalControl
import com.wangzan101.mika.settings.ApprovalStore
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.replay.FileRouteStore
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.core.run.Outbox
import com.wangzan101.mika.core.run.RunStore
import com.wangzan101.mika.core.usage.UsageLedger
import com.wangzan101.mika.task.FileOutboxStore
import com.wangzan101.mika.task.FileRunStateStore
import com.wangzan101.mika.task.LocalChannel
import com.wangzan101.mika.task.RunRecovery
import com.wangzan101.mika.task.TaskRecovery
import com.wangzan101.mika.task.TriggerOutcomes
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.task.TaskCenterState
import com.wangzan101.mika.teach.TeachRuntime
import com.wangzan101.mika.ui.ChatViewModel
import com.wangzan101.mika.ui.TaskActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.wangzan101.mika.cap.web.cdp.WebDevtools
import com.wangzan101.mika.cap.web.WebOwner
import com.wangzan101.mika.cap.web.SiteRegistry
import com.wangzan101.mika.cap.sandbox.SandboxOwner
import com.wangzan101.mika.core.workspace.SandboxTree
import com.wangzan101.mika.task.TaskEnvironment
import com.wangzan101.mika.task.ResourceScheduler
import com.wangzan101.mika.task.RemoteTaskHub
import com.wangzan101.mika.task.FileChildRunStore
import com.wangzan101.mika.task.TriggerRuntime
import com.wangzan101.mika.task.DefaultReminders

/**
 * App 容器:进程里共用的服务都在这里建一份,经各自的 Owner 接口交给安卓入口(界面、服务、广播、provider),
 * 其余代码经构造参数拿到。助手进程(HelperMain、ShellService)没有这个对象,不用这里的任何服务。
 */
class MikaApp : Application(), WebOwner, SandboxOwner, TaskEnvironment.Owner, PhoneServices.Owner,
    MemoryRuntime.Owner, ProviderStore.Owner, FileRouteStore.Owner, TaskRecovery.Owner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 手机能力的服务:内置助手、共用的 shell 连接、配对、「去设置」提示。 */
    override val phone: PhoneServices by lazy { PhoneServices(this) }

    /** 网页标签的 DevTools 会话入口:整个进程一份;连不上时经内置助手代连。 */
    override val webDevtools: WebDevtools by lazy { WebDevtools(phone.hub::openDevtoolsSocket) }

    /** 各任务的标签池共用的标签总数上限。 */
    val resources = ResourceScheduler()
    val detailedTraces by lazy { DetailedTraces(this) }

    val remoteTasks by lazy { RemoteTaskHub(this) }

    /** 通话功能：设置页负责开关与凭证；CallRuntime 是本地状态与实时语音的宿主，AndroidPhoneCallPort 是交给模型的工具入口。 */
    val calls by lazy { com.wangzan101.mika.calls.CallRuntime(this) }
    val callPort by lazy { com.wangzan101.mika.calls.AndroidPhoneCallPort(calls) }

    /** 微信渠道：凭证、监听和渠道适配器整个进程一份；任务仍由 TaskService 执行。 */
    val wechat by lazy {
        com.wangzan101.mika.wechat.WechatRuntime(this,
            com.wangzan101.mika.wechat.WechatStore(java.io.File(filesDir, "wechat"),
                com.wangzan101.mika.settings.KeystoreKeyCipher("mika-wechat-account")))
    }

    /** 本机授权的主屏唤醒/解锁；电脑连接和无人值守定时任务共用同一条确定性流程。 */
    val deviceAccess by lazy { com.wangzan101.mika.device.AndroidDeviceAccess(this) { phone.hub.shell.value } }

    /**
     * 电脑连接(MCP):开关、访问令牌(和服务商的 Key 一样加密存)、监听。局域网那种默认关着;
     * USB 那种由电脑经 adb 打开,只到这次关机为止(开机编号和 shell 里 `settings get global boot_count` 读到的一样)。
     */
    val mcp by lazy {
        val settingsDir = java.io.File(filesDir, "settings")
        val settings = com.wangzan101.mika.settings.McpSettings(settingsDir, com.wangzan101.mika.settings.KeystoreKeyCipher("mika-mcp-token"))
        val history = com.wangzan101.mika.task.PhoneHistory(conversations, com.wangzan101.mika.record.RunStore(this), detailedTraces.store,
            allowed = { settings.historyEnabled.value }, live = { remoteTasks.list(100) })
        com.wangzan101.mika.mcp.McpRuntime(this, settings,
            com.wangzan101.mika.settings.McpUsbSettings(settingsDir,
                bootId = { android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.BOOT_COUNT) ?: "null" },
                infoFile = { getExternalFilesDir(null)?.let { java.io.File(it, com.wangzan101.mika.core.mcp.McpUsb.INFO_FILE) } },
                migrateTaskOwner = remoteTasks::migrateUsbOwner),
            remoteTasks, deviceAccess,
            com.wangzan101.mika.settings.RelaySettings(settingsDir, com.wangzan101.mika.settings.KeystoreKeyCipher("mika-remote-relay")),
            history, callPort)
    }
    val childRuns by lazy { FileChildRunStore(java.io.File(filesDir, "children-v3.json")) }

    /** 外部 MCP server 的设置(与「连接电脑」的 inbound 设置分开)。 */
    val mcpServers by lazy {
        com.wangzan101.mika.settings.McpServerStore(
            java.io.File(filesDir, "settings"),
            com.wangzan101.mika.settings.KeystoreKeyCipher("mika-mcp-servers"),
            stdio = com.wangzan101.mika.core.cap.mcp.McpStdioLauncher { workspace, argv ->
                val process = AndroidSandbox(this, SandboxState.get(this)).openProcess(workspace, argv, null)
                object : com.wangzan101.mika.core.cap.mcp.McpStdioProcess {
                    override val stdin get() = process.stdin
                    override val stdout get() = process.stdout
                    override val stderr get() = process.stderr
                    override fun close() = process.close()
                }
            },
        )
    }
    override val tabBudget get() = resources.tabBudget

    /** 任务结束后留在后台接着运行的那一页;关掉时在来源对话那一轮记下原因(对话页那一轮下面显示「后台网页已关闭」)。 */
    override val pageKeeper: com.wangzan101.mika.cap.web.PageKeeper by lazy {
        com.wangzan101.mika.cap.web.PageKeeper(this, tabBudget).also { k ->
            k.onClosed = { p, reason ->
                p.runId?.let { runId ->
                    scope.launch(Dispatchers.IO) {
                        runCatching { conversations.updateTurn(p.conversationId, runId) { it.copy(keptPageClosed = reason.wire) } }
                            .onFailure { android.util.Log.w("MikaApp", "could not note the kept page closing", it) }
                    }
                }
            }
        }
    }

    /** 记忆、个人技能、开关与结果卡片提示。 */
    override val memory: MemoryRuntime by lazy { MemoryRuntime(this) }

    /** 本机的 token 用量账本:经模型配置建出的每个模型的每次调用都记在这里。 */
    val usage: UsageLedger by lazy { UsageLedger(java.io.File(filesDir, "usage-v1.json")) }

    /** 模型配置与 Key;建出的模型都套上计量,记到 [usage]。 */
    override val providers: ProviderStore by lazy {
        ProviderStore.create(this, usage, "ACS/${BuildConfig.VERSION_NAME}", usage::providerTokensToday,
            proactiveUsage = usage::proactiveTokensToday, proactiveLimit = { FeatureFlags.get(this).proactiveDailyTokenBudget() },
            proactiveCalls = usage::proactiveCallsToday)
    }

    /** 语音转文字的选择:整个进程一份,设置页改了输入框立刻看得到(两份实例互相看不到对方的 set)。 */
    val speech: com.wangzan101.mika.voice.SpeechSettings by lazy { com.wangzan101.mika.voice.SpeechSettings.get(this) }

    /** 语音输入的入口,输入框和悬浮胶囊共用。 */
    val voice: com.wangzan101.mika.voice.VoiceInput by lazy { com.wangzan101.mika.voice.VoiceInput(this, speech, providers) }

    /** 用 ChatGPT 登录:跑在 App 的作用域里,期间开前台服务撑住进程(见 [com.wangzan101.mika.settings.ChatGptSignIns])。 */
    val chatGptSignIn by lazy {
        com.wangzan101.mika.settings.ChatGptSignIns(scope,
            keepAlive = { com.wangzan101.mika.settings.ChatGptSignInService.start(this) },
            log = { msg, e -> Log.w("MikaChatGpt", msg, e) })
    }

    /** 经验路线。 */
    override val routes: FileRouteStore by lazy { FileRouteStore.create(this) }

    /** 异常退出后留下的系统改动的恢复;在跑的任务登记在这里。 */
    override val taskRecovery: TaskRecovery by lazy { TaskRecovery(this, phone.sharedShell) }

    /** 运行账本与送达账本:整个进程一份,任务服务和启动时的恢复共用(同一个文件不能有两份实例)。 */
    val runStore: RunStore by lazy { FileRunStateStore(java.io.File(filesDir, "runs-v3.json")) }
    val outbox: Outbox by lazy { Outbox(FileOutboxStore(java.io.File(filesDir, "outbox-v3.json"))) }

    /** 同对话下一件任务的持久队列:用户明确排队的和引导 fallback 都在这里,任务服务与界面共用。 */
    val followUpQueue: com.wangzan101.mika.task.FollowUpQueue by lazy {
        com.wangzan101.mika.task.FollowUpQueue(
            com.wangzan101.mika.task.FileFollowUpQueueStore(java.io.File(filesDir, "followups-v1.json")),
        )
    }

    /** 没结束的运行的善后(标中断、补送、告知):进程里只做一次,App 启动和任务服务启动都调它。 */
    val runRecovery: RunRecovery by lazy {
        val app = this
        fun localChannel(scheduled: Boolean) = LocalChannel { _, delivery ->
            TaskService.ensureChannels(app)
            TaskService.notifyDelivery(app, delivery, TaskService.nextResultId(), scheduled)
        }
        val local = localChannel(scheduled = false)
        val labels = com.wangzan101.mika.ui.ToolLabels(com.wangzan101.mika.core.assembly.knownTools())
        RunRecovery(runStore, outbox, { id -> if (id == LocalChannel.ID) local else wechat.channelFor(id) }, object : TriggerOutcomes {
            override fun interrupted(key: String, reason: String) = TriggerRuntime.interrupted(app, key, reason)
            override fun delivered(key: String) = TriggerRuntime.delivered(app, key)
            override fun actionFailed(key: String, reason: String) = TriggerRuntime.actionFailed(app, key, reason)
        }, conversations, scope, records = com.wangzan101.mika.record.RunStore(app).reader(), label = labels::label,
            appLabel = { com.wangzan101.mika.confirm.ConfirmationNotifier.appLabel(app, it) },
            scheduledLocalChannel = localChannel(scheduled = true))
    }

    /** 站点登记表(登录过的网站等):设置页和标签池共用。 */
    override val webSites: SiteRegistry by lazy { SiteRegistry(java.io.File(filesDir, "web")) }

    /** `files/sandbox/` 的树锁:安装、重置、命令、下载、附件都在它的许可里写。 */
    override val sandboxTree = SandboxTree()

    /** 任务从 App 拿的模型来源、评测钩子、屏幕画面的开关。 */
    override val tasks = TaskEnvironment()

    /** 沙箱状态:安装服务更新的,设置页与 Agent 看到的是同一份。 */
    override val sandboxState: SandboxState by lazy { SandboxState(this) }

    /** 对话记录:整个进程一份,任务服务、聊天界面、结果卡片的按钮共用。 */
    val conversations: ConversationStore by lazy { ConversationStore(this) }

    /** 最近一次系统分享尚未发送的草稿和它的私有图片副本。 */
    val sharedDrafts: SharedDraftStore by lazy { SharedDraftStore(java.io.File(filesDir, "shared-drafts")) }

    /** 用户自己打开的终端(按对话):只从界面进,不交给任何任务,也不写运行记录。 */
    val terminals: com.wangzan101.mika.terminal.TerminalHub by lazy {
        com.wangzan101.mika.terminal.TerminalHub(this, conversations)
    }

    /** 删对话(侧栏长按):停掉它的当前任务并删工作区,保留定时任务。 */
    val conversationDeleter: ConversationDeleter by lazy {
        val app = this
        ConversationDeleter(
            conversations, taskState.activeConversations,
            forgetRemoteTasks = { id ->
                if (com.wangzan101.mika.core.remote.RemoteTaskService.isConversation(id)) remoteTasks.forget(id)
            },
            cancelTasks = { id -> taskState.runs.value.filter { it.conversationId == id }.forEach { TaskService.cancel(app, it.key) } },
            schedulesOf = { id -> TriggerRuntime.list(app).filter { it.threadId == id }.map { it.id } },
            deleteWorkspace = { id ->
                // 工作区里有附件、用户发来的屏幕、任务写的文件;沙箱里的命令碰得到这里,和命令、导入、重置互斥着删
                SandboxDirs(app).deleteWorkspace(id)
            },
        )
    }

    /** 用户发来的屏幕(跟着各自的对话存在工作区里)。 */
    val userScreens: com.wangzan101.mika.chat.UserScreenFiles by lazy { com.wangzan101.mika.chat.UserScreenFiles(this) }

    /** 全局的询问 / 自主:整个进程一份,设置页和各任务共用。 */
    val approvals: ApprovalStore by lazy { ApprovalStore(java.io.File(filesDir, "approvals.json")) }

    val appAccess: com.wangzan101.mika.settings.AppAccessStore by lazy {
        com.wangzan101.mika.settings.AppAccessStore(java.io.File(filesDir, "app-access.json"))
    }

    /** 主动能力(实验):通知白名单、监听与本机收件箱。 */
    val proactive by lazy {
        com.wangzan101.mika.proactive.ProactiveRuntime.create(this,
            { com.wangzan101.mika.proactive.AppGate.of(appAccess.current()) },
            appAccess.state.map { com.wangzan101.mika.proactive.AppGate.of(it) }.distinctUntilChanged(),
            com.wangzan101.mika.proactive.TriageHooks(
            target = { providers.proactiveTarget() }, model = { call -> providers.proactiveTargeted(call) },
            tokensToday = { usage.proactiveTokensToday() }, callsToday = { usage.proactiveCallsToday() },
            usageVersion = { usage.version }, busy = taskState.busy,
        )) { phone.shellManager.commandRunner }
    }

    /** 首页推荐任务。文件还不存在时,由界面用当前语言的内置示例初始化一次。 */
    val recommendedTasks: com.wangzan101.mika.settings.RecommendedTaskStore by lazy {
        com.wangzan101.mika.settings.RecommendedTaskStore(java.io.File(filesDir, com.wangzan101.mika.settings.RecommendedTaskStore.FILE))
    }

    /** 全局的询问 / 自主和各任务自己的那一份;开发者选项里的「自主模式」经它改。 */
    val approvalControl: ApprovalControl by lazy { ApprovalControl(approvals) }

    /** 各 Run 的队列与展示状态跟 App 进程走，Service 重建时继续使用同一份。 */
    val taskState = TaskCenterState()

    /** 长期个人主会话与其独立任务，由进程持有。 */
    val personal by lazy { com.wangzan101.mika.personal.PersonalRuntime(this) }

    /** Mika 自己的界面此刻看不看得见。 */
    val foreground = AppForeground()

    /** 自身操作的进程内 UI 请求(开 Mika 的页/文件);任务服务发,MainActivity 处理。 */
    val selfUi = com.wangzan101.mika.self.SelfUi()

    /** 检查更新:查到的新版本跟进程走,侧栏、设置首页、关于页的红点看同一份。 */
    val updates: com.wangzan101.mika.about.UpdateChecker by lazy {
        com.wangzan101.mika.about.UpdateChecker(java.io.File(filesDir, "update-v1.json"), BuildConfig.VERSION_NAME,
            deviceAbis = android.os.Build.SUPPORTED_ABIS.toList())
    }

    internal val apkUpdater by lazy { com.wangzan101.mika.about.ApkUpdater(this) }
    internal val automaticUpdates by lazy { com.wangzan101.mika.about.AutomaticUpdates(this, apkUpdater) }

    /** 浮在别的 App 上的悬浮胶囊。 */
    val capsule: CapsuleController by lazy { CapsuleController(this, taskState, foreground, resources.takeoverQueue) }

    /** 人工示范。onCreate 里建好；在那之前的无障碍事件不采集。 */
    lateinit var teach: TeachRuntime
        private set
    val teachReady: Boolean get() = ::teach.isInitialized

    /** 对话页的状态跟进程走:界面关了再打开,正在跑的任务的步骤还在。 */
    val chat: ChatViewModel by lazy {
        val app = this
        ChatViewModel(
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            taskState.state,
            taskState.takeoverStage,
            object : TaskActions {
                override fun start(goal: String, conversationId: String, presetId: String?) =
                    TaskService.start(app, goal, conversationId, presetId = presetId)
                override fun steer(conversationId: String, messageId: String, text: String) = TaskService.start(app, text, conversationId, messageId)
                override fun enqueueFollowUp(conversationId: String, messageId: String, text: String, startIfIdle: Boolean) =
                    TaskService.enqueueFollowUp(app, conversationId, messageId, text, startIfIdle = startIfIdle)
                override fun cancelFollowUp(conversationId: String, messageId: String): Boolean =
                    app.followUpQueue.cancel(messageId) != null
                override fun drainFollowUps(conversationId: String) = TaskService.drainFollowUps(app, conversationId)
                override fun withdrawSteer(conversationId: String, messageId: String) = taskState.run(conversationId)?.withdrawSteer(messageId) ?: false
                override fun cancel() = TaskService.cancel(app)
                override fun resume() = TaskService.resume(app)
                override fun takeOver() = TaskService.takeOver(app)
                // 小窗里的人工介入:只让任务在下一个动屏动作前停下,不搬走任务、不关小窗
                // 无人参与的兜底路径也要搬家:先搬 App 到主屏,再停自动操作
                override fun pauseForHuman() {
                    taskState.runs.value.firstOrNull { it.state.value is com.wangzan101.mika.core.agent.TaskState.Running }
                        ?.let { run -> run.handAppToUser(); run.userTookControl() }
                }
                // 接管 = 把那个 App 搬到用户主屏 + 停掉自动操作,小窗留着当提示
                override fun pauseForHumanIn(conversationId: String) {
                    val run = taskState.run(conversationId)
                    if (run != null) {
                        run.handAppToUser()
                        run.userTookControl()
                    } else {
                        // 任务已经结束(run 撤掉了、虚拟屏也释放了),但小窗还停在最后一帧:
                        // 按记下的最后一个 App 在主屏打开它
                        val pkg = taskState.lastPageOf(conversationId)
                        if (com.wangzan101.mika.BuildConfig.DEBUG) {
                            android.util.Log.d("ACS-Pip", "pauseForHumanIn no-run conv=$conversationId last=$pkg")
                        }
                        if (pkg != null) {
                            CoroutineScope(Dispatchers.IO).launch {
                                runCatching {
                                    // 交出去了就按正常用 App 来:声音恢复成任务前的样子
                                    // (run 已经撤掉:声音在任务收尾时已经恢复,这里只负责把 App 打开)
                                    val r = com.wangzan101.mika.cap.phone.PhoneServices.of(app).hub.shell.value?.runCommand(
                                        "am start --display 0 -f 0x18000000 -n \$(cmd package resolve-activity --brief $pkg | tail -n 1)",
                                    )
                                    if (com.wangzan101.mika.BuildConfig.DEBUG) {
                                        android.util.Log.d("ACS-Pip", "launchLast pkg=$pkg exit=${r?.getInt("exitCode", -1)}")
                                    }
                                }
                            }
                        }
                    }
                }
                override fun handBack() = TaskService.handBack(app)
                override fun finishedMyself() = TaskService.finishedMyself(app)
                override fun skip() = TaskService.skip(app)
                override fun answer(text: String) = TaskService.answer(app, text)
                override fun approve(key: Int) = TaskService.approve(app, key)
                override fun decline(key: Int) = TaskService.decline(app, key)
                override fun show(conversationId: String) = taskState.show(conversationId)

                // 按下那一刻就换成该对话任务的编号:之后切了对话、或那个任务换了,动作也不会落到别的任务上
                private fun key(conversationId: String) = taskState.run(conversationId)?.key
                override fun cancelIn(conversationId: String) { key(conversationId)?.let { TaskService.cancel(app, it) } }
                override fun resumeIn(conversationId: String) { key(conversationId)?.let { TaskService.resume(app, it) } }
                override fun takeOverIn(conversationId: String) { key(conversationId)?.let { TaskService.takeOver(app, runKey = it) } }
                override fun handBackIn(conversationId: String) { key(conversationId)?.let { TaskService.handBack(app, runKey = it) } }
                override fun finishedMyselfIn(conversationId: String) { key(conversationId)?.let { TaskService.finishedMyself(app, runKey = it) } }
                override fun skipIn(conversationId: String) { key(conversationId)?.let { TaskService.skip(app, runKey = it) } }
                override fun answerIn(conversationId: String, text: String) { key(conversationId)?.let { TaskService.answer(app, text, it) } }
                override fun approveIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.approve(app, key, it) } }
                override fun declineIn(conversationId: String, key: Int) { key(conversationId)?.let { TaskService.decline(app, key, it) } }
                override fun togglePipSoundIn(conversationId: String) { taskState.run(conversationId)?.togglePipSound() }
            },
            conversations,
            followUps = followUpQueue.changes,
            serviceBusy = taskState.busy,
            appLabel = { ConfirmationNotifier.appLabel(app, it) },
            // 虚拟屏上打开过 App,或在用内置浏览器:画中画才有画面可看(只建了空屏的不算)
            screenOpen = tasks.previewOpen
                .stateIn(scope, SharingStarted.Eagerly, tasks.agentAppShown.value || tasks.webScreenOpen.value),
            endedRunId = taskState.endedRunId,
            // 按对话取它自己的任务,不用服务对外那一份(并行时那是显示中的别的任务)
            liveRunId = { taskState.run(it)?.runId?.value },
            endedRunIds = taskState.endedRunIds,
            parallelFlag = { FeatureFlags.get(app).speedFlags().parallelTasks },
            shownTask = taskState.shownTask,
            activeConversations = taskState.activeConversations,
            runGoal = { taskState.run(it)?.goal },
            runState = { taskState.run(it)?.state },
            runNotes = memory.notes,
            learning = AppLearningActions(app, memory),
            memoryItems = memory.items(),
            // 附件进对话的工作区,不需要运行环境已准备好:设备支持就给附件按钮
            sandboxReady = SandboxState.get(app).status.map { it !is SandboxStatus.Unsupported }
                .stateIn(scope, SharingStarted.Eagerly, SandboxState.get(app).status.value !is SandboxStatus.Unsupported),
            sharedFiles = taskState.sharedFiles,
            activities = taskState.activities,
            steers = taskState.steers,
            summarizing = taskState.summarizing,
            importAttachments = { id, uris ->
                val sandbox = AndroidSandbox(app, SandboxState.get(app))
                val dirs = SandboxDirs(app)
                Attachments.importInto(app, uris.map(Uri::parse), dirs.workspace(id), dirs.gate, dirs.tree, sandbox::freeBytes) { sandbox.workspaceBytes(id) }
            },
            describeAttachments = { uris -> AttachFiles.describe(app, uris) },
            deletionImpact = conversationDeleter::impact,
            removeConversation = { id -> followUpQueue.dropConversation(id); conversationDeleter.delete(id) },
            keptPage = pageKeeper.page,
            closeKept = { pageKeeper.close(com.wangzan101.mika.core.cap.web.KeptPageClose.User) },
            branchWorkspace = AndroidBranchWorkspace(app),
            // 标题后面加当前界面语言的「分支」后缀;源标题太长时先截短,后缀留着
            branchTitle = { base -> ChatCopy.branchTitle(base, tr(R.string.chat_branch_title_suffix)) },
            sharedDrafts = sharedDrafts,
            sharedDraftUri = { name ->
                sharedDrafts.imageFile(name)?.let { file ->
                    androidx.core.content.FileProvider.getUriForFile(app, com.wangzan101.mika.chat.AttachFilesProvider.authority(app.packageName), file).toString()
                }.orEmpty()
            },
            teaching = { teach.blocksTasks() },
            onTeachingBlocked = {
                android.widget.Toast.makeText(app, tr(R.string.teach_blocked_task), android.widget.Toast.LENGTH_LONG).show()
            },
            presets = { com.wangzan101.mika.task.PresetFiles.list(app) },
            presetEnabledWriter = { id, enabled -> com.wangzan101.mika.task.PresetFiles.setEnabled(app, id, enabled) },
            pluginUiProvider = { com.wangzan101.mika.task.PluginUiFiles.list(app) },
            creatorModeInitial = com.wangzan101.mika.settings.CreatorPrefs.creatorMode(app),
            presetIdInitial = com.wangzan101.mika.settings.CreatorPrefs.presetId(app),
            creatorModeWriter = { on -> com.wangzan101.mika.settings.CreatorPrefs.setCreatorMode(app, on) },
            presetIdWriter = { id -> com.wangzan101.mika.settings.CreatorPrefs.setPresetId(app, id) },
        )
    }

override fun onCreate() {
// 免提代接开着就随 App 起服务(只监听响铃,不占资源)
// ACS-8 零设置版额外延后到 super.onCreate 之后，避免 Application 初始化阶段起服务闪退。
if (!BuildConfig.AUTO_CALL_SETUP && com.wangzan101.mika.calls.AcousticAnswer.enabled(this)) {
runCatching { com.wangzan101.mika.calls.AcousticAnswerService.start(this) }
}
        // AI 接听开着就再把后台待命拉起来:装完 App、或系统把进程杀了之后,进程会重建,
        // 但待命服务不会自己回来,来电就没人接(实测:重装后打进来的电话直接变成"未接")。
        runCatching {
            val app = this
            kotlin.concurrent.thread(isDaemon = true, name = "call-standby-restore") {
                runCatching {
                    val runtime = app.calls
                    // 设置是异步读盘的,刚起进程时可能还是默认值:最多等 20 秒,等到授权状态成立再拉服务
                    var tries = 0
                    while (tries < 25 && !runtime.hasAuthorizedIncomingStandby()) {
                        Thread.sleep(800)
                        tries++
                    }
                    // 常开保护:AI 电话 + 自动接听必须一直开着。
                    // 每次进程起来都检查一次,被系统/升级改成关了就当场改回开(每次启动只做一次,不刷盘)。
                    val prefs = app.getSharedPreferences("mika_call_settings", android.content.Context.MODE_PRIVATE)
                    val alwaysOn = prefs.getBoolean("always_on_v1", false)
                    val st0 = runtime.settings.state.value
                    // 用户亲手关过就别改回开(否则关不掉)
                    val userDisabled = prefs.getBoolean("user_disabled", false)
                    if (!userDisabled && (!st0.enabled || !st0.autoAnswer)) {
                        runCatching { runtime.settings.save(st0.copy(enabled = true, autoAnswer = true)) }
                    }
                    if (!alwaysOn) prefs.edit().putBoolean("always_on_v1", true).apply()
                    val st = runtime.settings.state.value
                    val authorized = runtime.hasAuthorizedIncomingStandby()
                    val r = if (authorized) {
                        kotlinx.coroutines.runBlocking { runtime.startBackgroundStandby() }
                    } else {
                        null
                    }
                    com.wangzan101.mika.task.ReminderLog.append(
                        app,
                        "call standby restore: waited=" + (tries * 800) + "ms authorized=" + authorized +
                            " enabled=" + st.enabled + " autoAnswer=" + st.autoAnswer + " alwaysOn=" + alwaysOn +
                            " bgAuth=" + st.backgroundStandbyAuthorized +
                            " result=" + (r?.let { (if (it.ok) "ok " else "fail ") + it.message } ?: "-"),
                    )
                }
            }
        }

super.onCreate()
        runCatching { com.wangzan101.mika.task.StartupRecovery.start(this) }
// 语音同传：把引擎装给 agent（core 只认端口；没装就没有那组工具）
        com.wangzan101.mika.voice.InterpretPortImpl.install(this)
        // 微信代接:启动时预合成开场白。实测来电时现合成要 10 秒以上,对方早挂了。
        if (BuildConfig.WECHAT_CALL) {
            runCatching { com.wangzan101.mika.wechat.WeChatGreeting.warm(this) }
        }
        // 1.79:看图定位统计落盘,HONOR 上 logcat 是空的也能看到命中/尝试数
        // 1.85:把上次跑出来的接地统计读回来,重启后不归零(顺带喂给 UI 的建议文案)
        runCatching {
            val f = java.io.File(getExternalFilesDir(null) ?: filesDir, "grounding.txt")
            if (f.exists()) {
                val kv = f.readText().split(" ").mapNotNull { p ->
                    val i = p.indexOf('='); if (i > 0) p.substring(0, i) to p.substring(i + 1) else null
                }.toMap()
                fun n(k: String) = kv[k]?.toLongOrNull() ?: 0L
                com.wangzan101.mika.core.vision.GroundingStats.restore(
                    com.wangzan101.mika.core.vision.GroundingStats.Counts(n("attempts"), n("hits"), n("misses"), n("bySight")),
                )
            }
        }
        // 1.89:提示词体积写文件,配合 grounding.txt 一起看
        // 1.99:接地成功时把「同帧截图 + 框」落盘,方便离线核对位置对不对
        com.wangzan101.mika.core.vision.GroundingStats.shotSink = { png, box, target ->
            runCatching {
                val dir = java.io.File(getExternalFilesDir(null) ?: filesDir, "grounding-shots")
                dir.mkdirs()
                val ts = System.currentTimeMillis()
                val name = ts.toString() + "_" + target.take(12).replace(Regex("[^\\p{L}\\p{N}]"), "_")
                java.io.File(dir, name + ".png").writeBytes(png)
                java.io.File(dir, name + ".txt").writeText((box?.joinToString(",") ?: "-") + " " + target)
            }
        }
        com.wangzan101.mika.core.agent.PromptMetrics.sink = { line ->
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                java.io.File(dir, "prompt-size.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
            }
        }
        // 微信代接需要通知监听常驻:组件默认 enabled=false,这里在自家 App 内打开并请求重绑
        runCatching {
            val cn = android.content.ComponentName(this, com.wangzan101.mika.proactive.NoticeListenerService::class.java)
            packageManager.setComponentEnabledSetting(
                cn,
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
            android.service.notification.NotificationListenerService.requestRebind(cn)
        }
        // 启动自检:通知使用权/无障碍缺失时提醒恢复(AI 接听依赖这两项)
        // 无障碍重新绑定要一两秒:启动当下不查(会误报),4 秒和 8 秒各核一次;
        // 缺通知使用权会提醒,8 秒时若已恢复就撤掉提醒
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        for (delayMs in longArrayOf(4_000, 8_000)) {
            mainHandler.postDelayed({ runCatching { com.wangzan101.mika.selfcheck.PermissionSelfCheck.run(this) } }, delayMs)
        }
        // 首响/分段打点:一行一个 span,PC 侧按 rid 算 P50/P90/P99
        com.wangzan101.mika.core.agent.LatencyTrace.sink = { line ->
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                java.io.File(dir, "latency.log").appendText(line + "\n")
            }
        }
        // P1:限速状态落盘,App 重启后日配额延续
        com.wangzan101.mika.core.action.PacingBudget.load = {
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                val f = java.io.File(dir, "pacing.json")
                if (f.exists()) f.readText() else null
            }.getOrNull()
        }
        com.wangzan101.mika.core.action.PacingBudget.save = { body ->
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                java.io.File(dir, "pacing.json").writeText(body)
            }
        }
        // 2.28:动作审计流。每步一行:时间/工具/危险等级/参数/结果,用户可回看"它为什么这么做"
        com.wangzan101.mika.core.action.AuditLog.sink = { line ->
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                java.io.File(dir, "audit.log").appendText(line + "\n")
            }
        }
        com.wangzan101.mika.core.vision.GroundingStats.sink = { c ->
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                java.io.File(dir, "grounding.txt").writeText(
                    "attempts=" + c.attempts + " hits=" + c.hits + " misses=" + c.misses + " bySight=" + c.bySight,
                )
            }
        }
        // 1.80:每次看屏定位一行明细,写文件;HONOR 没 logcat 也能算命中率和耗时
        com.wangzan101.mika.core.vision.GroundingStats.logSink = { line ->
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                java.io.File(dir, "grounding-log.txt").appendText(line + "\n")
            }
        }
        // 调试探针：仅调试包允许 phone_tap_ocr 的 _forceWaitMs（用于验证等待循环）
        com.wangzan101.mika.core.cap.phone.PhoneDebug.allowForceWait = BuildConfig.DEBUG
        com.wangzan101.mika.core.cap.phone.PhoneDebug.forceSkipProbe = {
            java.io.File(filesDir, "debug-force-wait").exists()
        }
        // 上次进程在复制或绑定分享草稿途中退出时留下的临时文件;目录至多保留一份有效草稿。
        runCatching { sharedDrafts.cleanup() }
        // 界面以外的文字(通知、服务、悬浮胶囊)按 App 语言取
        AppLanguage.applyDefaultLocale(this)
        UiText.source = ResourceTexts { AppLanguage.resources(this) }
        teach = TeachRuntime(this, taskState)
        teach.recover()
        registerActivityLifecycleCallbacks(foreground)
        val flags = FeatureFlags.get(this)
        // 用户点了「完全退出」:进程可能被无障碍服务重新拉起。胶囊照样接线(开关按退出算关着,见 CapsuleController),
        // 但运行环境准备和没结束的运行的善后先不做,免得刚退出就冒出一条通知;用户下次打开 Mika 时补上(见 [resumeAfterQuit])。
        val quit = flags.quitRequested()
        // 设置 › 网络代理:Mika 自己的连接从第一个请求起就按它走;SOCKS 代理的账号密码经全进程的认证器给
        com.wangzan101.mika.settings.NetProxyStore.get(this)
        com.wangzan101.mika.core.net.NetProxy.shared.installSocksAuth()
        // 内置浏览器:设了代理才给 WebView 设上(读设置要解密,放到后台;没设代理不为此加载 WebView)
        scope.launch(Dispatchers.IO) { runCatching { com.wangzan101.mika.cap.web.WebProxy.apply(this@MikaApp) } }
        capsule.start()
        // 内置助手的真实现,并开始看着助手(Mika 进程起来后,还活着的助手会自己交接 Binder)
        phone.shellManager.start()
        // 连接一可用就补上默认打开的几项能力
        phone.recovery.start()
        // 告诉内置助手:Mika 被杀后要不要把它拉起来(胶囊一直显示或有任务在跑时才要;退出期间都不要)
        com.wangzan101.mika.cap.phone.setup.RestoreWishSync(
            phone.hub, flags.capsuleModeChanges(), taskState.busy, phone.recoverySettings.consent,
            phone.recovery.accessibility, flags.quitChanges(),
        ).start()
        // 上次异常退出时留下的改动(App 被静音)在这里恢复
        scope.launch { taskRecovery.recover() }
        // 上次进程被杀时没结束的运行:现在就标为中断并告知,不等任务服务起来
        if (!quit) runRecovery.recover().let { if (it.isNotEmpty()) Log.w("MikaTask", "${it.size} runs interrupted by process restart") }
        // 用户已绑定并打开微信渠道时恢复监听；完全退出期间由各运行入口统一拒绝补起
        wechat.ensureRunning()
        if (flags.proactive()) proactive.start(paused = quit)
        // 先对一下设备时区;退出期间不排闹钟,重新打开时再补排
        if (!quit) scope.launch(Dispatchers.IO) {
            runCatching {
                DefaultReminders.ensure(this@MikaApp)
                TriggerRuntime.syncTimeZone(this@MikaApp)
                TriggerRuntime.rearm(this@MikaApp)
            }
        }
        // 进程被任何原因拉起（开机、无障碍绑定、系统回收后重建）就恢复 AI 接电话常驻；
        // 只有用户开过自动接听、且已授权后台待命才起，不擅自占前台
        if (!quit) scope.launch(Dispatchers.IO) {
            runCatching {
                // 交给常开保护统一处理:开关摆回开、待命拉起来、并排好 15 分钟巡检
                com.wangzan101.mika.calls.CallGuard.ensure(this@MikaApp)
                com.wangzan101.mika.calls.CallGuard.scheduleWatchdog(this@MikaApp)
                // 纯流量重启后助手起不来;连上 Wi-Fi 的那一刻就点火,不用等巡检
                com.wangzan101.mika.calls.CallGuard.listenForNetwork(this@MikaApp)
            }
        }
        // 自动归档:太久没新消息的对话收进归档(设置里开着才跑);退出期间等下次打开再补
        if (!quit) autoArchiveNow()
        // 给电脑跑的「经 USB 连接」脚本;顺带清掉上次开机留下的 USB 连接信息
        scope.launch(Dispatchers.IO) { runCatching { mcp.writeUsbScript() }.onFailure { Log.w("MikaMcp", "cannot write USB script", it) } }
        // 上次导出写到一半被杀留下的空壳条目
        scope.launch { runCatching { ShareExporter(this@MikaApp).cleanPending() } }
        // 上次进程留下的网页上传副本
        scope.launch { runCatching { WebFiles.clearStale(this@MikaApp, SandboxDirs(this@MikaApp).gate) } }
        // 更新已经装上后,关于页下好的安装包
        scope.launch(Dispatchers.IO) { runCatching { apkUpdater.dropInstalled() } }
        // 运行环境没准备好(首次启动、Mika 升级后)就在后台准备,不联网、对用户不可见
        if (!quit) RuntimePreparer.ensure(this)
        // 沙箱就绪(启动时已就绪,或刚装好)就把技能目录核对一次:App 更新带来的脚本马上能用
        scope.launch {
            SandboxState.get(this@MikaApp).status.first { it is SandboxStatus.Ready }
            val state = SandboxState.get(this@MikaApp)
            runCatching { SkillsSync.sync(SandboxDirs(this@MikaApp)) { state.status.value is SandboxStatus.Ready } }
        }
    }

    /**
     * 按设置把太久没有新消息的对话收进归档:启动时跑一次,设置里改了天数也跑一次。
     * 正在跑任务的对话和用户此刻在看的对话不动;之后再有新的一轮写进来会自动取消归档。
     */
    fun autoArchiveNow() {
        val days = FeatureFlags.get(this).autoArchiveDays()
        if (days <= 0) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                AutoArchive.run(
                    conversations, days,
                    running = taskState.activeConversations.value,
                    currentId = (conversations.currentChat() as? CurrentChat.Open)?.id,
                    isRunning = { it in taskState.activeConversations.value },
                )
            }.onFailure { Log.w("MikaChat", "could not auto archive conversations", it) }
        }
    }

    /** 用户重新打开 Mika:补上退出时略过的启动工作(见 [com.wangzan101.mika.quit.MikaQuit])。 */
    fun resumeAfterQuit() {
        runRecovery.recover()
        RuntimePreparer.ensure(this)
        autoArchiveNow()
        mcp.ensureRunning()
        wechat.ensureRunning()
        if (FeatureFlags.get(this).proactive()) proactive.start(paused = false)
        scope.launch(Dispatchers.IO) {
            runCatching {
                DefaultReminders.ensure(this@MikaApp)
                TriggerRuntime.syncTimeZone(this@MikaApp)
                TriggerRuntime.rearm(this@MikaApp)
            }.onFailure { Log.w("MikaTrigger", "could not restore schedules after quit", it) }
        }
    }
}
