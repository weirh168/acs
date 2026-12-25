package com.wangzan101.mika.ui

import com.wangzan101.mika.compat.AndroidCompat

import com.wangzan101.mika.i18n.AppLanguage
import com.wangzan101.mika.i18n.tr
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import com.wangzan101.mika.ui.components.KeyboardDismissArea
import com.wangzan101.mika.ui.components.glassSource
import com.wangzan101.mika.ui.components.rememberGlassBackdrop
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.wangzan101.mika.confirm.ConfirmationNotifier
import com.wangzan101.mika.memory.MemoryRuntime
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.compose.ui.platform.LocalContext
import com.wangzan101.mika.settings.ChannelSettingsJump
import com.wangzan101.mika.settings.FeatureFlags
import com.wangzan101.mika.cap.web.WebHandover
import com.wangzan101.mika.cap.web.WebSites
import com.wangzan101.mika.browser.UserBrowser
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.calls.AutoCallSetup
import com.wangzan101.mika.R
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.about.Diagnostics
import com.wangzan101.mika.about.DiagnosticsCollector
import com.wangzan101.mika.about.MikaLinks
import com.wangzan101.mika.about.ReleaseInfo
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.chat.CurrentChat
import com.wangzan101.mika.chat.SharedDraft
import com.wangzan101.mika.chat.SharedDraftImporter
import com.wangzan101.mika.chat.SharedDraftStore
import com.wangzan101.mika.record.RunStore
import com.wangzan101.mika.replay.FileRouteStore
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.settings.LicenseStore
import com.wangzan101.mika.settings.Prerequisites
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.SystemStatusMonitor
import com.wangzan101.mika.core.shell.HandoffJournal
import com.wangzan101.mika.cap.phone.PhoneServices
import com.wangzan101.mika.cap.phone.setup.DeveloperSettings
import com.wangzan101.mika.cap.phone.setup.PairingNotifier
import com.wangzan101.mika.core.shell.BuiltinShellStatus
import com.wangzan101.mika.core.knowledge.GuideCatalog
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.animationsOff
import com.wangzan101.mika.ui.theme.appearanceDark
import com.wangzan101.mika.ui.theme.systemBarsFor

class MainActivity : ComponentActivity() {
    private lateinit var monitor: SystemStatusMonitor

    /** 刚跳去系统通知设置:回来后要核对一次,给用户一个明确的「生效/没生效」。 */
    private var awaitNotifFix = false
    private var requestedConversation by mutableStateOf<String?>(null)
    private var requestedCalls by mutableStateOf(false)
    private var requestedBrowser by mutableStateOf(false)
private var requestedModels by mutableStateOf(false)
    private var requestedPhoneSetup by mutableStateOf(false)
    private var requestedAutoWireless by mutableStateOf(false)
    private var requestedUsbGuide by mutableStateOf(false)
    private var requestedCallHistoryId by mutableStateOf<String?>(null)
    private var openTeach by mutableStateOf(false)
    private var requestedSharedDraft by mutableStateOf<SharedDraftRequest?>(null)
    private var shareJob: Job? = null
    private var shareSerial = 0L
    private var shareInCurrent = false
    private var shareHandled = false

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // 用户选过「不再询问」时系统不再弹窗,只能去设置里打开
        if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) openNotificationSettings()
        monitor.refresh()
    }

    // 安卓 12 及以前套上 App 里选的语言;13 起系统自己套
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            (application as MikaApp).chat.cancelPendingSharedDraft()
        }
        requestedConversation = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)
        requestedCalls = intent.getBooleanExtra(EXTRA_OPEN_CALLS, false)
        requestedBrowser = intent.getBooleanExtra(EXTRA_OPEN_BROWSER, false)
requestedModels = intent.getBooleanExtra(EXTRA_OPEN_MODELS, false)
        requestedPhoneSetup = intent.getBooleanExtra(EXTRA_OPEN_PHONE_SETUP, false)
        requestedAutoWireless = intent.getBooleanExtra(EXTRA_AUTO_WIRELESS, false)
        requestedUsbGuide = intent.getBooleanExtra(EXTRA_USB_GUIDE, false)
if (BuildConfig.AUTO_CALL_SETUP) {
AutoCallSetup.requestPermissionsOnce(this)
}
        requestedCallHistoryId = intent.getStringExtra(EXTRA_CALL_HISTORY_ID)
        takeTeach(intent)
        shareInCurrent = savedInstanceState?.getBoolean(STATE_SHARE_IN_CURRENT, false) ?: false
        shareHandled = savedInstanceState?.getBoolean(STATE_SHARE_HANDLED, false) ?: false
        // 已处理完的分享在旋转/重建时不重复触发;真正的冷启动分享或尚未完成的后台分享继续收下。
        if (!shareHandled && (savedInstanceState == null || intent.action == Intent.ACTION_SEND)) {
            receiveShare(intent, inCurrentConversation = shareInCurrent)
        }
        monitor = SystemStatusMonitor(this, PhoneServices.of(this).shellControl)
        val store = ProviderStore.get(this)
        setContent {
            // 外观按设置来,改了当场换;系统栏图标的深浅跟着界面
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            MikaTheme(dark = dark, reduceMotion = animationsOff(this)) {
                // 在输入框外面点一下或拖动就收起键盘,全 App 统一
                KeyboardDismissArea(Modifier.fillMaxSize()) {
                    MikaRoot(
                        store, monitor, ::perform, requestedConversation, { requestedConversation = null },
                        requestedCalls, requestedCallHistoryId, { requestedCalls = false; requestedCallHistoryId = null },
                        requestedBrowser, requestedModels,
                        { requestedModels = false }, { requestedBrowser = false },
                        requestedPhoneSetup, { requestedPhoneSetup = false }, requestedAutoWireless, requestedUsbGuide,
                        requestedSharedDraft,
                        onSharedDraftOpened = { accepted, draft ->
                            requestedSharedDraft = null
                            shareHandled = true
                            // 处理完后换掉 intent,避免后续旋转屏幕再次把这次分享当成新分享或重复弹失败提示。
                            setIntent(Intent(this@MainActivity, MainActivity::class.java))
                            if (!accepted) {
                                (application as MikaApp).sharedDrafts.discard(draft.image)
                                Toast.makeText(this@MainActivity, R.string.share_draft_failed, Toast.LENGTH_SHORT).show()
                            }
                        },
                        openTeach = openTeach,
                        onTeachOpened = { openTeach = false },
                    )
                }
            }
        }
    }

override fun onRequestPermissionsResult(
requestCode: Int,
permissions: Array<String>,
grantResults: IntArray,
) {
super.onRequestPermissionsResult(requestCode, permissions, grantResults)
if (requestCode == AutoCallSetup.AUTO_PERMISSION_REQUEST && BuildConfig.AUTO_CALL_SETUP) {
// 权限弹窗点完后重新执行零设置：这次才会真正启动 AcousticAnswerService。
runCatching { AutoCallSetup.ensure(application as MikaApp) }
}
}

override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val app = application as MikaApp
        shareJob?.cancel()
        requestedConversation = intent.getStringExtra(EXTRA_OPEN_CONVERSATION)
        requestedCalls = intent.getBooleanExtra(EXTRA_OPEN_CALLS, false)
        requestedBrowser = intent.getBooleanExtra(EXTRA_OPEN_BROWSER, false)
requestedModels = intent.getBooleanExtra(EXTRA_OPEN_MODELS, false)
        requestedPhoneSetup = intent.getBooleanExtra(EXTRA_OPEN_PHONE_SETUP, false)
        requestedAutoWireless = intent.getBooleanExtra(EXTRA_AUTO_WIRELESS, false)
        requestedUsbGuide = intent.getBooleanExtra(EXTRA_USB_GUIDE, false)
        requestedCallHistoryId = intent.getStringExtra(EXTRA_CALL_HISTORY_ID)
        if (requestedConversation != null || intent.getBooleanExtra(EXTRA_OPEN_TEACH, false)) {
            app.chat.cancelPendingSharedDraft()
        }
        takeTeach(intent)
        requestedSharedDraft?.let { app.sharedDrafts.discard(it.draft.image) }
        requestedSharedDraft = null
        // 界面已在后台存活时收到分享:放入当前打开的会话,而不是新建会话。
        shareInCurrent = true
        shareHandled = false
        receiveShare(intent, inCurrentConversation = true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SHARE_IN_CURRENT, shareInCurrent)
        outState.putBoolean(STATE_SHARE_HANDLED, shareHandled)
    }

    private fun rejectShare() {
        shareHandled = true
        setIntent(Intent(this, MainActivity::class.java))
        Toast.makeText(this, R.string.share_draft_failed, Toast.LENGTH_SHORT).show()
    }

    private fun receiveShare(intent: Intent, inCurrentConversation: Boolean) {
        if (intent.action != Intent.ACTION_SEND) return
        shareJob?.cancel()
        val type = intent.type.orEmpty()
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
        if (text.length > SharedDraftStore.MAX_TEXT_CHARS) {
            rejectShare()
            return
        }
        when {
            type == "text/plain" -> {
                if (text.isBlank()) {
                    rejectShare()
                    return
                }
                requestedSharedDraft = SharedDraftRequest(SharedDraft("", text), ++shareSerial, inCurrentConversation)
            }
            type.startsWith("image/") -> {
                val uri = if (AndroidCompat.supportsTypedParcelableExtras()) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (uri == null || (intent.clipData?.itemCount ?: 0) > 1) {
                    rejectShare()
                    return
                }
                shareJob = lifecycleScope.launch {
                    val prepared = try {
                        SharedDraftImporter(this@MainActivity, (application as MikaApp).sharedDrafts).image(text, uri, type)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                    if (prepared == null) rejectShare()
                    else requestedSharedDraft = SharedDraftRequest(prepared, ++shareSerial, inCurrentConversation)
                }
            }
            else -> rejectShare()
        }
    }

    private var updateWatch: Job? = null

    override fun onStart() {
        super.onStart()
        // 用户先前点了「完全退出」:打开 Mika 就回来,胶囊和退出时略过的启动工作在这里补上
        com.wangzan101.mika.quit.MikaQuit.resume(this)
        monitor.start()
        // 每次打开都悄悄查一次新版本(两分钟内连着打开的只查一次),失败不吭声
        val app = application as MikaApp
        val check = app.updates.autoCheckInBackground()
        updateWatch = lifecycleScope.launch {
            check.join()
            app.automaticUpdates.watch(app.updates.state)
        }
        // 电脑连接开着、服务却不在(被系统停过、从后台没能起来):界面在前台时补起来
        (application as MikaApp).mcp.ensureRunning()
    }

override fun onResume() {
super.onResume()
if (BuildConfig.AUTO_CALL_SETUP) {
// 不放在 Application/onCreate：ACS-8 的零设置只能在前台、且权限已授予后启动服务。
        runCatching { AutoCallSetup.ensure(application as MikaApp) }
        }
        // 默认拨号器角色被系统/用户改走后，自动接听没有 InCallService 可绑定。
        runCatching { com.wangzan101.mika.setup.AutoSetup.ensureDialerRole(this) }
        monitor.refresh()
        // 从系统通知设置回来:告诉用户改好没有,不用再回自检卡自己找
        if (awaitNotifFix) {
            awaitNotifFix = false
            monitor.mainHandler().postDelayed({
                val now = monitor.status.value
                val ok = now.notificationsAllowed && !now.attentionLowered
                android.widget.Toast.makeText(
                    this,
                    tr(
                        if (ok) R.string.sweep_ui_notif_fix_ok else R.string.sweep_ui_notif_fix_failed,
                    ),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }, 500)
        }
        // 回到前台时按最新设置查一次自动归档(启动时也查过,这里照顾长期不退出的进程)
        (application as MikaApp).autoArchiveNow()
    }

    override fun onStop() {
        updateWatch?.cancel()
        monitor.stop()
        super.onStop()
    }

    override fun onDestroy() {
        shareJob?.cancel()
        // 还没绑到对话的私有副本随这次接收结束清掉;已接受的草稿由 CurrentChat 恢复,不在这里删除。
        requestedSharedDraft?.let { (application as MikaApp).sharedDrafts.discard(it.draft.image) }
        requestedSharedDraft = null
        if (isFinishing) {
            (application as MikaApp).chat.cancelPendingSharedDraft()
        }
        super.onDestroy()
    }

    private val phone get() = PhoneServices.of(this)

    private fun perform(fix: Fix) {
        when (fix) {
            Fix.OpenAccessibility -> open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            Fix.OpenAppInfo -> open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            Fix.AllowNotifications -> {
                val needsGrant = AndroidCompat.requiresPostNotificationsPermission() &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                // 记一笔:回来后要告诉用户到底改好没有,别让他自己再猜
                awaitNotifFix = true
                if (needsGrant) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) else openNotificationSettings()
            }
            Fix.OpenAttentionChannel -> { awaitNotifFix = true; openChannelSettings(TaskService.CHANNEL_ATTENTION) }
            Fix.OpenResultChannel -> { awaitNotifFix = true; openChannelSettings(TaskService.CHANNEL_RESULT) }
Fix.OpenProgressChannel -> { awaitNotifFix = true; openChannelSettings(TaskService.CHANNEL_PROGRESS) }
Fix.OpenReminderVoiceChannel -> { awaitNotifFix = true; openChannelSettings(com.wangzan101.mika.task.ReminderVoiceService.CHANNEL_ID) }
            Fix.OpenPairingChannel -> { awaitNotifFix = true; openChannelSettings(PairingNotifier.ensureChannel(this).id) }
            Fix.AddModel -> Unit // 设置页自己处理
            // 换页由 MikaRoot 处理
            Fix.OpenPhoneSetup, Fix.RepairPhoneHelper -> Unit
            Fix.RetryPhoneHelper -> phone.pairing.scope.launch {
                phone.sharedShell.reconnect()
                phone.shellControl.retry()
            }
            Fix.UnpairPhoneHelper -> phone.pairing.scope.launch { phone.recovery.unpair() }
            Fix.OpenAboutPhone -> openFirst(DeveloperSettings.aboutPhone())
            Fix.OpenDeveloperOptions -> openFirst(DeveloperSettings.developerOptionsPage())
            Fix.OpenUsbDebugging -> openFirst(DeveloperSettings.usbDebuggingPage())
            Fix.OpenWirelessDebugging -> openFirst(DeveloperSettings.wirelessDebuggingPage())
            Fix.OpenWifi -> openFirst(DeveloperSettings.wifiPage())
        }
    }

    private fun appNotificationSettings() =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)

    private fun openNotificationSettings() = open(appNotificationSettings())

    /** 直接打开某个通知频道的设置页;系统没有这个页面时退回应用通知总页。 */
    /**
     * 跳到某个通知类别。
     *
     * 国产 ROM 多数不认通道 id,只会打开「通知管理」的类别列表;所以先发深链,
     * 再让 [ChannelSettingsJump] 用无障碍把同名类别行点开,真正落到那一类通知上。
     */
    private fun openChannelSettings(channelId: String) {
        val page = lifecycleScope
        page.launch {
            val ok = ChannelSettingsJump.open(this@MainActivity, channelId, channelTitle(channelId))
            if (!ok) Log.i(TAG, "channel jump stopped at list for $channelId")
        }
    }

    /** 通道 id 对应的类别名,和建通道时用的是同一份字符串。 */
    private fun channelTitle(channelId: String): String = when (channelId) {
        TaskService.CHANNEL_ATTENTION -> getString(R.string.channel_attention)
        TaskService.CHANNEL_RESULT -> getString(R.string.channel_result)
TaskService.CHANNEL_PROGRESS -> getString(R.string.channel_progress)
com.wangzan101.mika.task.ReminderVoiceService.CHANNEL_ID -> getString(R.string.reminder_voice_channel)
        else -> "" // 配对通道的名字来自 PhoneSetupCopy,交给列表页即可
    }

    /** 依次试,第一个能打开的就用:各家设置页不一定都认同一个入口。 */
    private fun openFirst(intents: List<Intent>) {
        val hit = intents.firstOrNull { it.resolveActivity(packageManager) != null } ?: intents.last()
        open(hit)
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no activity for ${intent.action}", e)
        }
    }

    private fun takeTeach(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_OPEN_TEACH, false)) return
        openTeach = true
        (application as MikaApp).teach.prefill(intent.getStringExtra(EXTRA_TEACH_GOAL))
        intent.removeExtra(EXTRA_OPEN_TEACH)
    }

    companion object {
        const val EXTRA_OPEN_CONVERSATION = "open_conversation"
        const val EXTRA_OPEN_CALLS = "open_calls"
        const val EXTRA_OPEN_BROWSER = "open_browser"
    const val EXTRA_OPEN_MODELS = "open_models"
        const val EXTRA_OPEN_PHONE_SETUP = "open_phone_setup"
        const val EXTRA_AUTO_WIRELESS = "auto_wireless"
        const val EXTRA_USB_GUIDE = "usb_guide"
        const val EXTRA_CALL_HISTORY_ID = "call_history_id"
        const val EXTRA_OPEN_TEACH = "open_teach"
        const val EXTRA_TEACH_GOAL = "teach_goal"
    /** 外部塞进来的一段提示词，直接填进输入框（语音同传三击整理文档用）。 */
    const val EXTRA_PROMPT = "prompt"
        private const val STATE_SHARE_IN_CURRENT = "share_in_current"
        private const val STATE_SHARE_HANDLED = "share_handled"
        private const val TAG = "MikaMain"
    }
}

/** 用系统浏览器打开外部链接(GitHub、X 等);没有浏览器时提示一句。 */
internal fun openInBrowser(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, AboutCopy.NO_BROWSER, Toast.LENGTH_SHORT).show()
    }
}

/** 依次试 [candidates],第一个 [start] 成功的就停;都不行返回 false。系统设置页各家不一定都有,靠这个退回通用页。 */
internal fun <T> firstThatStarts(candidates: List<T>, start: (T) -> Boolean): Boolean = candidates.any(start)

private data class SharedDraftRequest(val draft: SharedDraft, val serial: Long, val inCurrentConversation: Boolean = false)

/**
 * 页面切换:对话页是根,侧栏和设置等入口把页面压进 [NavStack],返回键和页面上的返回按钮都走 [NavStack.back]。
 * 各页面只通过回调进出,不知道彼此。
 */
@Composable
private fun MikaRoot(
    store: ProviderStore,
    monitor: SystemStatusMonitor,
    activityFix: (Fix) -> Unit,
    requestedConversation: String?,
    onConversationOpened: () -> Unit,
    requestedCalls: Boolean,
    requestedCallHistoryId: String?,
    onCallsOpened: () -> Unit,
    requestedBrowser: Boolean = false,
    requestedModels: Boolean = false,
    onModelsOpened: () -> Unit = {},
    onBrowserOpened: () -> Unit = {},
    requestedPhoneSetup: Boolean = false,
    onPhoneSetupOpened: () -> Unit = {},
    requestedAutoWireless: Boolean = false,
    requestedUsbGuide: Boolean = false,
    sharedDraft: SharedDraftRequest?,
    onSharedDraftOpened: (Boolean, SharedDraft) -> Unit,
    openTeach: Boolean,
    onTeachOpened: () -> Unit,
) {
    val context = LocalContext.current
    // ACS-6 加固:签名不符或挂着调试器时，整个界面不进入业务。
    var hardenedBlock by remember { mutableStateOf(com.wangzan101.mika.settings.Integrity.hardenedBlock(context)) }
    // 回到前台时再查一次:启动后才挂上调试器/注入框架也不能继续用。
    LifecycleStartEffect(Unit) {
        if (hardenedBlock == null) {
            hardenedBlock = com.wangzan101.mika.settings.Integrity.hardenedBlock(context)
        }
        onStopOrDispose {}
    }
    val blockedMessage = hardenedBlock
    if (blockedMessage != null) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            androidx.compose.material3.Text(
                blockedMessage,
                style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                color = MikaTheme.colors.ink,
            )
        }
        return
    }
    var focusedCallHistoryId by remember { mutableStateOf<String?>(null) }
    val personalStart = remember { FeatureFlags.get(context).personalStart() }
    // 开机页(个人助手)已下线:一律从对话首页起步
    val nav = rememberNavStack(Route.Chat)
    var mineSheet by remember { mutableStateOf(false) }
    var quitConfirm by remember { mutableStateOf(false) }
    var adminFromMine by remember { mutableStateOf(false) }
    var filesFromDrawer by rememberSaveable { mutableStateOf(false) }
    var filesConversation by rememberSaveable { mutableStateOf<String?>(null) }
    // 从设置页「重新配对」进来时先回到配对一步
    var setupRepair by rememberSaveable { mutableStateOf(false) }
    var phoneUsbGuide by rememberSaveable { mutableStateOf(false) }
    // 首次上手正在走哪一步;为空时不在上手流程里。配置模型页从哪儿来就回哪儿去
    var onboarding by rememberSaveable { mutableStateOf<OnboardingStep?>(null) }
    val onFix: (Fix) -> Unit = { fix ->
        when (fix) {
            Fix.AddModel -> nav.push(Route.Models)
            Fix.OpenPhoneSetup, Fix.RepairPhoneHelper -> {
                setupRepair = fix == Fix.RepairPhoneHelper
                nav.push(Route.PhoneSetup)
            }
            else -> activityFix(fix)
        }
    }
    var runId by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceRunId by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceLegacyText by rememberSaveable { mutableStateOf<String?>(null) }
    val status by monitor.status.collectAsState()
    val roles by store.roles.collectAsState()
    val hasMain = roles.main != null
    val check = Prerequisites.check(status, hasMain, FeatureFlags.get(context).degradedScreen())
    HandoffJournal.note("check", "phoneReady=${check.phoneReady} canStart=${check.canStartTask} " +
        "problems=${check.problems.joinToString { it::class.simpleName ?: "?" }}")
    val app = context.applicationContext as MikaApp
    // 查到的新版本:侧栏、设置首页、关于页的红点都看它
    val updateState by app.updates.state.collectAsState()
    val autoUpdate by app.automaticUpdates.enabled.collectAsState()
    val readyUpdate by app.automaticUpdates.ready.collectAsState()
    LaunchedEffect(requestedConversation) {
        if (requestedConversation != null) {
            if (requestedConversation == "personal-main") nav.show(Route.Personal)
            else {
                app.chat.openConversation(requestedConversation)
                nav.reset()
            }
            onConversationOpened()
        }
    }
    LaunchedEffect(requestedBrowser) {
        if (requestedBrowser) {
            nav.push(Route.Browser)
            onBrowserOpened()
        }
    }
    LaunchedEffect(requestedPhoneSetup) {
        if (requestedPhoneSetup) {
            setupRepair = false
            phoneUsbGuide = requestedUsbGuide
            nav.push(Route.PhoneSetup)
            if (requestedAutoWireless) {
                runCatching { (context.applicationContext as? MikaApp)?.phone?.pairing?.begin() }
                activityFix(Fix.OpenWirelessDebugging)
            }
            onPhoneSetupOpened()
        }
    }
    LaunchedEffect(requestedModels) {
        if (requestedModels) {
            nav.push(Route.Models)
            onModelsOpened()
        }
    }
    LaunchedEffect(requestedCalls, requestedCallHistoryId) {
        if (requestedCalls) {
            focusedCallHistoryId = requestedCallHistoryId
            nav.push(Route.Calls)
            onCallsOpened()
        }
    }
    LaunchedEffect(sharedDraft) {
        val draft = sharedDraft?.draft
        if (draft != null) {
            val accepted = app.chat.openSharedDraft(draft, inCurrentConversation = sharedDraft.inCurrentConversation)
            if (accepted) nav.reset()
            onSharedDraftOpened(accepted, draft)
        }
    }
    // 消费任务或内部通知入口提交的自身操作请求。
    suspend fun openSelfFile(file: com.wangzan101.mika.self.SelfFileRequest) {
        if (!AttachFiles.openSent(context, file.conversationId, file.path)) {
            Toast.makeText(context, R.string.self_file_failed, Toast.LENGTH_SHORT).show()
        }
    }
    fun openSelfUrl(url: String, newTab: Boolean = false, show: Boolean = true) {
        nav.push(Route.Browser)
        val browser = UserBrowser.of(context)
        val error = if (newTab) browser.openInNewTab(url, select = show) else browser.open(url)
        error?.let { Toast.makeText(context, R.string.self_browser_failed, Toast.LENGTH_SHORT).show() }
    }
    fun openSelfLogin(host: String) {
        nav.push(Route.Browser)
        UserBrowser.of(context).openFavorite(com.wangzan101.mika.browser.FavoriteSite(host, loggedIn = false))
            ?.let { Toast.makeText(context, R.string.self_browser_failed, Toast.LENGTH_SHORT).show() }
    }
    val selfRequest by app.selfUi.request.collectAsState()
    LaunchedEffect(selfRequest?.id) {
        val r = selfRequest ?: return@LaunchedEffect
        when {
            r.url != null -> openSelfUrl(r.url, r.newTab, r.show)
            r.loginHost != null -> openSelfLogin(r.loginHost)
            r.file != null -> openSelfFile(r.file)
            r.screen != null -> nav.push(r.screen.route())
        }
        app.selfUi.consumed(r.id)
    }
    val release = remember { Build.VERSION.RELEASE }
    // 结果卡片上点了「看看」:打开技能分段
    val memoryRuntime = remember { MemoryRuntime.of(context) }
    val phoneSetup = remember { PhoneServices.of(context).setupPrompt }
    val openMemory by memoryRuntime.openRequest.collectAsState()
    LaunchedEffect(openMemory) { if (openMemory != null) nav.push(Route.Memory) }
    LaunchedEffect(openTeach) {
        if (openTeach) {
            nav.push(Route.Teach)
            onTeachOpened()
        }
    }
    // 第一次打开:欢迎 → 配置模型 → 手机操作;配过模型的跳过前两步,手机操作已就绪或看过引导的跳过最后一步
    val onboardingState = remember { OnboardingState(context) }
fun onboardingInputs() = Onboarding.Inputs(
hasMainModel = if (BuildConfig.AUTO_CALL_SETUP) true else store.roles.value.main != null,
modelSetupDone = if (BuildConfig.AUTO_CALL_SETUP) true else onboardingState.modelSetupDone(),
phoneNeeded = if (BuildConfig.AUTO_CALL_SETUP) false else status.builtinShell != BuiltinShellStatus.Running && status.sdkInt >= Prerequisites.MIN_SDK &&
!FeatureFlags.get(context).degradedScreen(),
phoneGuideSeen = if (BuildConfig.AUTO_CALL_SETUP) true else phoneSetup.guideSeen(),
    )
    fun goOnboarding(step: OnboardingStep?) {
        onboarding = step
        when (step) {
            // 上手的每一步都直接放在对话页上面一层,做完回到对话页
            OnboardingStep.Welcome -> nav.show(Route.Welcome)
            OnboardingStep.Model -> nav.show(Route.ModelSetup)
            OnboardingStep.Phone -> { setupRepair = false; nav.show(Route.PhoneSetup) }
            null -> nav.reset()
        }
    }
    LaunchedEffect(Unit) {
        if (BuildConfig.ACS3_MODELS_SEED) {
            // ACS-8 管理员版：首次启动直接带入 ACS-3 的全部模型参数，不用重新配置。
            com.wangzan101.mika.settings.BuiltInAcs3Models.ensure(
                store,
                java.io.File(context.filesDir, "settings/builtin-acs3-models.seeded"),
            )
        }
        if (!isAdminDevice(context)) {
            val licenseStore = LicenseStore(context)
            licenseStore.ensureAutoTrial()
            if (!BuildConfig.ACS_MEMBER && licenseStore.trialCleanupNeeded()) {
                // 非会员版旧逻辑：3 天免费到期清掉原来的模型。
                // 清掉服务商/Key，并重新引导用户配置自己的模型。
                store.providers.value.map { it.id }.forEach(store::removeProvider)
                onboardingState.resetModelSetup()
                licenseStore.markTrialCleaned()
            }
            if (licenseStore.trialLocked() || (BuildConfig.ACS_MEMBER &&
                    licenseStore.load()?.let { it.active() && it.canUseBuiltInModel() } == true)) {
                // 试用期/月会员使用固定内置模型。
                com.wangzan101.mika.settings.BuiltInAgnes.ensure(store)
            }
            if (BuildConfig.ACS_MEMBER) {
                val lic = licenseStore.load()
                if (lic != null && lic.active() && !lic.canUseBuiltInModel()) {
                    // 年会员必须使用自己的模型：移除预置的固定 AGNES 模型。
                    val builtIn = store.providers.value.filter {
                        it.name == com.wangzan101.mika.settings.BuiltInAgnes.NAME ||
                            it.baseUrl.contains("agnes", ignoreCase = true)
                    }
                    if (builtIn.isNotEmpty()) {
                        builtIn.forEach { store.removeProvider(it.id) }
                        onboardingState.resetModelSetup()
                    }
                }
            }
        }
        if (onboarding == null && requestedConversation == null && nav.current != Route.Personal) {
            Onboarding.start(onboardingInputs())?.let(::goOnboarding)
        }
    }
val rawPhoneSetupNeeded by phoneSetup.needed.collectAsState()
val phoneSetupNeeded = if (BuildConfig.AUTO_CALL_SETUP) false else rawPhoneSetupNeeded
    // 页面有自己的返回处理时(设置页里的子页、侧栏)由它们先接;这里只管退回上一页
    BackHandler(enabled = nav.canGoBack) { nav.back() }
    val back: () -> Unit = { nav.back() }
    // 聊天页离开组合树时保留列表位置和输入内容，返回设置页等子页面后原样恢复。
    val screenStates = rememberSaveableStateHolder()
    when (nav.current) {
        Route.PhoneSetup -> PhoneSetupScreen(
            status, setupRepair, onFix,
            onboarding = onboarding == OnboardingStep.Phone,
            initialUsbAsked = phoneUsbGuide,
        ) {
            phoneUsbGuide = false
            phoneSetup.markGuideSeen()
            if (onboarding == OnboardingStep.Phone) goOnboarding(null) else nav.back()
        }
        Route.Welcome -> WelcomeScreen { goOnboarding(OnboardingStep.Model) }
        Route.ModelSetup -> {
            val inOnboarding = onboarding == OnboardingStep.Model
            ModelSetupScreen(
                store, onboarding = inOnboarding,
                onBack = { if (inOnboarding) goOnboarding(OnboardingStep.Welcome) else nav.back() },
                onDone = {
                    if (inOnboarding) {
                        onboardingState.markModelSetupDone()
                        goOnboarding(Onboarding.next(OnboardingStep.Model, onboardingInputs()))
                    } else nav.back()
                },
            )
        }
        Route.Chat, Route.Personal -> screenStates.SaveableStateProvider(nav.current.name) {
            // 对话页重新看得见(回到前台、从别的页面回来):补上别处存进来的轮次,接上别处开始的任务
            LifecycleStartEffect(Unit) {
                app.chat.refresh()
                onStopOrDispose {}
            }
            ChatWithDrawer(
                vm = app.chat,
                check = check,
                reduceMotion = MikaTheme.reduceMotion,
                conversations = { ConversationStore.shared(context).list(includeArchived = true) },
                conversationChanges = ConversationStore.shared(context).changes,
                conversationTitle = { ConversationStore.shared(context).title(it) },
                search = ConversationStore.shared(context).search,
                onCalls = { nav.pushFromDrawer(Route.Calls) },
                onPlans = { nav.pushFromDrawer(Route.Plans) },
                onMemory = { nav.pushFromDrawer(Route.Memory) },
                onSettings = { nav.pushFromDrawer(Route.Settings) },
                onBrowser = { nav.pushFromDrawer(Route.Browser) },
                onFiles = { filesFromDrawer = true; filesConversation = app.chat.ui.value.conversationId; nav.pushFromDrawer(Route.Files) },
                onScreens = { nav.pushFromDrawer(Route.Screens) },
                onAbout = { nav.pushFromDrawer(Route.About) },
                updateAvailable = AboutCopy.drawerDot(updateState),
                reopen = nav.reopenDrawer,
                onReopened = nav::drawerReopened,
                onPersonal = { nav.show(Route.Personal) },
                showPersonal = personalStart,
                onRegularChat = nav::reset,
                resetKey = nav.resetSerial,
            ) { openDrawer ->
                Box(Modifier.fillMaxSize()) {
                    val readyRelease = readyUpdate?.takeIf { autoUpdate && it.apkUrl == updateState.update?.apkUrl }
                    val updateBackdrop = if (readyRelease != null) rememberGlassBackdrop() else null
                    Box(Modifier.fillMaxSize().glassSource(updateBackdrop)) {
                        if (nav.current == Route.Personal) PersonalAgentScreen(
                            runtime = app.personal,
                            voice = app.voice,
                            onOpenDrawer = openDrawer,
                            onOpenTask = { id -> app.chat.openPersonalTask(id); nav.reset() },
                            memoryRuntime = memoryRuntime,
                            onModels = { nav.push(Route.Models) },
                            onPickSpeech = { nav.push(Route.SpeechModel) },
                        ) else ChatScreen(
                            vm = app.chat,
                            check = check,
                            frames = app.taskState.frames,
                            webOpen = app.tasks.webScreenOpen,
                            pipInput = app.taskState.pipInput,
                            pipSoundOn = app.taskState.pipSoundOn,
                            pipOperateEnabled = FeatureFlags.get(context).pipOperate(),
                            reduceMotion = MikaTheme.reduceMotion,
                            onOpenDrawer = openDrawer,
                            onOpenPlans = { nav.push(Route.Plans) },
                            bottomNav = {
                                com.wangzan101.mika.ui.ChatBottomNav(
                                    onNew = { app.chat.newConversation() },
                                    // 直接落到「技能」子页,而不是停在「记忆」
                                    // 直接落到「技能」子页:页面看到 openRequest 会自己切分段
                                    onSkills = {
                                        memoryRuntime.requestOpen(com.wangzan101.mika.memory.MemoryOpen(null))
                                        nav.push(Route.Memory)
                                    },
                                    onMine = { mineSheet = true },
                                )

                            },
                            onOpenFiles = { filesFromDrawer = false; filesConversation = app.chat.ui.value.conversationId; nav.push(Route.Files) },
                            openSettings = { nav.push(Route.Settings) },
                            openRun = { runId = it; nav.push(Route.Run) },
                            phoneSetupNeeded = phoneSetupNeeded && status.builtinShell != BuiltinShellStatus.Running,
                            openPhoneSetup = { onFix(Fix.OpenPhoneSetup) },
                            loadSource = { id ->
                                withContext(Dispatchers.IO) { evidenceSource(RunStore(context).events(id)) { ConfirmationNotifier.appLabel(context, it) } }
                            },
                            openSource = { id, legacy ->
                                sourceRunId = id
                                sourceLegacyText = legacy
                                nav.push(Route.Source)
                            },
                            voice = app.voice,
                            openSpeechModel = { nav.push(Route.SpeechModel) },
                            onOpenTeach = { hint ->
                                app.teach.prefill(hint)
                                nav.push(Route.Teach)
                            },
                        )
                        if (mineSheet) {
                            com.wangzan101.mika.ui.MineSheet(
                                onSettings = { nav.push(Route.Settings) },
                                // 普通用户版不展示 App 内生成激活码的入口；发码走管理员电脑上的脚本。
                                // HARDENED(ACS-6) 连入口代码都不保留。
                                // 管理员构建（ACS-2/ACS-3）在手机内发 ACS-6 非对称激活码；
                                // ACS-6 没有私钥，也不显示这个入口。
                                onAdmin = if (BuildConfig.ADMIN_CODE_GENERATOR && isAdminDevice(context)) ({ adminFromMine = true }) else null,
                                onFiles = {
                                    filesFromDrawer = false
                                    filesConversation = app.chat.ui.value.conversationId
                                    nav.push(Route.Files)
                                },
                                onAbout = { nav.push(Route.About) },
                                onCalls = { nav.push(Route.Calls) },
                                onPlans = { nav.push(Route.Plans) },
                                onQuit = { quitConfirm = true },
                                onDismiss = { mineSheet = false },
                            )
                        }
                        if (quitConfirm) {
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { quitConfirm = false },
                                title = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(com.wangzan101.mika.R.string.quit_title)) },
                                text = { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(com.wangzan101.mika.R.string.quit_confirm_body)) },
                                confirmButton = {
                                    androidx.compose.material3.TextButton({ quitConfirm = false; com.wangzan101.mika.quit.MikaQuit.quit(context) }) {
                                        androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(com.wangzan101.mika.R.string.quit_confirm_action))
                                    }
                                },
                                dismissButton = {
                                    androidx.compose.material3.TextButton({ quitConfirm = false }) { androidx.compose.material3.Text(androidx.compose.ui.res.stringResource(com.wangzan101.mika.R.string.cancel)) }
                                },
                            )
                        }
                        if (BuildConfig.ADMIN_CODE_GENERATOR && adminFromMine) {
                            com.wangzan101.mika.ui.AdminCodeDialog(isAdmin = isAdminDevice(context)) { adminFromMine = false }
                        }
                    }
                    var installUpdate by remember { mutableStateOf<ReleaseInfo?>(null) }
                    readyRelease?.let { release ->
                        UpdateReadyCapsule(
                            release,
                            onInstall = {
                                installUpdate = release
                                app.automaticUpdates.dismiss(release)
                            },
                            onTimeout = { app.automaticUpdates.dismiss(release) },
                            onDisable = { app.automaticUpdates.setEnabled(false) },
                            backdrop = updateBackdrop,
                            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 54.dp),
                        )
                    }
                    installUpdate?.let { release ->
                        UpdateSheet(release, BuildConfig.VERSION_NAME, BuildConfig.BETA,
                            onOpenUrl = { openInBrowser(context, it) }, onDismiss = { installUpdate = null })
                    }
                }
            }
        }
        Route.Settings -> {
            val autonomous by app.approvals.autonomous.collectAsState()
            val chatUi by app.chat.ui.collectAsState()
            SettingsScreen(store, status, release, onFix, onBack = back, onOpenPlans = { nav.push(Route.Plans) }, onOpenMemory = { nav.push(Route.Memory) },
                onOpenModels = { nav.push(Route.Models) },
                autonomous = autonomous, onAutonomous = app.approvalControl::setAutonomous,
                updateVersion = updateState.update?.version, onOpenAbout = { nav.push(Route.About) },
                mcpServers = app.mcpServers,
                callsEnabled = app.calls.settings.state.collectAsState().value.enabled,
                presets = chatUi.presetOptions,
                selectedPreset = chatUi.presetId,
                creatorMode = chatUi.creatorMode,
                onRefreshPresets = app.chat::refreshPresets,
                onSelectPreset = app.chat::selectPreset,
                onSetPresetEnabled = app.chat::setPresetEnabled,
                onCreatorMode = app.chat::setCreatorMode,
                onStartCreator = {
                    app.chat.setCreatorMode(true)
                    app.chat.input("用创造模式帮我创建一个可复用的 Workflow：")
                    android.widget.Toast.makeText(
                        app,
                        "已进入 Creator mode，请描述要创建的 Workflow",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                    nav.reset()
                })
        }
        Route.Models -> ModelsScreen(store, onBack = back, onOpenSpeech = { nav.push(Route.SpeechModel) }, onOpenUsage = { nav.push(Route.Usage) })
        Route.Usage -> UsageScreen(app.usage, store, onBack = back, onOpenUrl = { openInBrowser(context, it) })
        Route.SpeechModel -> SpeechModelScreen(store, onBack = back)
        Route.About -> AboutScreen(
            versionName = BuildConfig.VERSION_NAME, build = BuildConfig.GIT_HASH, beta = BuildConfig.BETA,
            update = updateState,
            issueUrl = remember {
                MikaLinks.issueUrl(
                    MikaLinks.Device(
                        Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, AndroidCompat.sdkInt,
                        BuildConfig.VERSION_NAME, BuildConfig.GIT_HASH,
                    ),
                )
            },
            onCheck = app.updates::checkInBackground,
            autoUpdate = autoUpdate,
            onAutoUpdate = app.automaticUpdates::setEnabled,
            onOpenUrl = { openInBrowser(context, it) },
            onBack = back,
            diagnostics = {
                Diagnostics.render(DiagnosticsCollector.collect(context, status))
            },
        )
        Route.License -> LicensesScreen(onBack = back)
        Route.Browser -> BrowserScreen(remember { UserBrowser.of(context) }, onBack = back)
        Route.Files -> FileLibraryScreen(app.chat, filesConversation, filesFromDrawer, onBack = back, onAdded = { id ->
            app.chat.openConversation(id)
            val opened = app.chat.ui.value.conversationId == id
            if (opened) nav.reset()
            opened
        }, onOpenSource = { id, target ->
            app.chat.openConversationAt(id, target)
            val opened = app.chat.ui.value.conversationId == id
            if (opened) nav.reset()
            opened
        })
        Route.Memory -> {
            val registry = remember { WebSites.registry(context) }
            val sites by registry.entries.collectAsState()
            val webSites = WebSitesState(
                sites = sites,
                onOpenLogin = { WebHandover.showLogin(context, it) },
                onLogout = { WebSites.login(context).logout(it) },
                onLogoutAll = { WebSites.logoutAll(context) },
            )
            val routeStore = remember { FileRouteStore.shared(context) }
            var routes by remember { mutableStateOf<List<com.wangzan101.mika.core.replay.Route>?>(null) }
            // 第一次取记忆要读盘解密,放到后台线程;页面的协程跟着这一屏走
            val vmScope = rememberCoroutineScope()
            fun reloadRoutes() { vmScope.launch { routes = withContext(Dispatchers.IO) { runCatching { routeStore.all() }.getOrNull() } } }
            LaunchedEffect(Unit) { reloadRoutes() }
            val vm by rememberUiState<MemoryViewModel?>(null) {
                value = withContext(Dispatchers.IO) {
                    val bundled = com.wangzan101.mika.skills.BuildSkills.catalog()
                    MemoryViewModel(
                        memoryRuntime.store(), memoryRuntime.settings(), memoryRuntime.skills(),
                        vmScope, memoryRuntime.file().brokenNotice,
                        wipe = { memoryRuntime.scope.launch(Dispatchers.IO) { memoryRuntime.wipeAll() } },
                        onForgotten = { id -> memoryRuntime.scope.launch(Dispatchers.IO) { memoryRuntime.stripMemory(setOf(id)) } },
                        runnableScripts = bundled.runnableScripts(),
                        appDrafts = memoryRuntime.appKnowledge(),
                        builtinSkillNames = bundled.items.map { it.name }.toSet(),
                        onSkillRetired = { app.teach.forget(it) },
                    )
                }
            }
            vm?.let { m ->
                // 从结果卡片的「看看」进来:直接看技能分段
                LaunchedEffect(m) {
                    val open = memoryRuntime.openRequest.value
                    if (open != null) m.select(if (open.draftId != null) Segment.Pending else Segment.Skills)
                }
                MemoryDataScreen(
                    m, webSites, routes,
                    onToggleRoute = { id -> vmScope.launch { withContext(Dispatchers.IO) { routeStore.update(id) { r -> r.copy(disabled = !r.disabled) } }; reloadRoutes() } },
                    onDeleteRoute = { id -> vmScope.launch { withContext(Dispatchers.IO) { routeStore.remove(id) }; reloadRoutes() } },
                    onClearRoutes = {
                        vmScope.launch { withContext(Dispatchers.IO) { routeStore.clear() }; reloadRoutes() }
                    },
                    onBack = { memoryRuntime.requestOpen(null); nav.back() },
                )
            }
        }
        Route.Run -> {
            val id = runId
            val vm = remember(id) { id?.let { RunTimelineViewModel(
                    RunStore(context), it, resolveMemory = app.chat::usedMemoryTexts,
                    alive = { run -> app.taskState.runs.value.any { r -> r.runId.value == run } },
                ) } }
            if (vm != null) RunTimelineScreen(vm, back) else LaunchedEffect(Unit) { nav.back() }
        }
        Route.Source -> {
            val vm = remember(sourceRunId, sourceLegacyText) {
                SourceViewModel(RunStore(context), sourceRunId, sourceLegacyText) { ConfirmationNotifier.appLabel(context, it) }
            }
            SourceScreen(vm, back)
        }
        Route.Plans -> PlansScreen(context, onBack = back, onOpenConversation = {
            app.chat.openConversation(it)
            nav.reset()
        })
        Route.Teach -> TeachScreen(
            app.teach,
            onBack = { nav.back() },
            onOpenDrafts = {
                memoryRuntime.requestOpen(com.wangzan101.mika.memory.MemoryOpen(app.teach.ui.value.session?.draftId))
                nav.push(Route.Memory)
            },
        )
        Route.Screens -> ScreensScreen(app.taskState, onBack = back, onOpenConversation = {
            app.chat.openConversation(it)
            nav.reset()
        })
        Route.Calls -> CallSettingsScreen(app.calls, onBack = back, standalone = true, initialHistoryCallId = focusedCallHistoryId)
    }
}

/** 自身工具能打开的 Mika 顶层页;只给这几页,不给权限/root/开发者子页。 */
private fun com.wangzan101.mika.core.self.SelfScreen.route(): Route = when (this) {
    com.wangzan101.mika.core.self.SelfScreen.Chat -> Route.Chat
    com.wangzan101.mika.core.self.SelfScreen.Settings -> Route.Settings
    com.wangzan101.mika.core.self.SelfScreen.Memory -> Route.Memory
    com.wangzan101.mika.core.self.SelfScreen.Plans -> Route.Plans
    com.wangzan101.mika.core.self.SelfScreen.Browser -> Route.Browser
    com.wangzan101.mika.core.self.SelfScreen.Models -> Route.Models
    com.wangzan101.mika.core.self.SelfScreen.Usage -> Route.Usage
    com.wangzan101.mika.core.self.SelfScreen.Screens -> Route.Screens
    com.wangzan101.mika.core.self.SelfScreen.About -> Route.About
}
