package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.capability.Capability
import com.wangzan101.mika.core.capability.CapabilityKey
import com.wangzan101.mika.core.capability.CapabilityStatus
import com.wangzan101.mika.core.capability.Paced
import com.wangzan101.mika.core.uistate.DwellStop
import com.wangzan101.mika.core.uistate.IdleScroll
import com.wangzan101.mika.core.uistate.PlacePace
import com.wangzan101.mika.core.uistate.dwellStopped
import com.wangzan101.mika.core.capability.PromptEnv
import com.wangzan101.mika.core.uistate.Surface
import com.wangzan101.mika.core.observation.Look
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.uistate.ScreenPort
import com.wangzan101.mika.core.tool.AgentTool
import com.wangzan101.mika.core.tool.ArgError
import com.wangzan101.mika.core.tool.PACKAGE_NAME_RE
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.uistate.EffectKind
import com.wangzan101.mika.core.uistate.ScreenSnapshot
import com.wangzan101.mika.core.uistate.sessions
import com.wangzan101.mika.core.action.PacingBudget
import com.wangzan101.mika.core.action.RiskWatch
import com.wangzan101.mika.core.tool.ToolExecution
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 手机:手机那一套屏幕工具、打开 App 与链接。
 * [pacing] 是在 App 里一步一步操作的节奏(见 [AppPacing]):改动屏幕的动作之前补足停留,限制浏览快慢的 App 屏数有上限;
 * [appPace] 按包名给出 App 知识对浏览快慢的说法;[idle] 给了时新的一屏上的停留里轻轻滚几下(见 [IdleScroll])。
 */
internal class PhoneCapability(
    val screen: ScreenPort,
    /** 提速开关 deepLinks:提供打开链接的工具。 */
    val deepLinks: Boolean,
    pacing: AppPacing = AppPacing.Off,
    appPace: (String) -> PlacePace = { PlacePace.NORMAL },
    idle: IdleScroll? = null,
    /** 按包名取节奏：“像人”只对选中的 App 生效时用它。 */
    paceForApp: (String?) -> AppPacing = { pacing },
) : Capability {
    val dwell = AppDwell(pacing, paceForApp, appPace, idle)

    override val id = PHONE
    private val tools = PhoneGroup.tools

    override val folds = true

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> {
        val gated = tools.map { AppProtocolGate(it, this) }
        return gated.map { if (it.name == "phone_run") it else SerializedPhoneTool(it) } +
            SerializedPhoneTool(PhoneAppAction(gated))
    }

    override val family = PHONE_FAMILY

    override val surface = Surface(PHONE_FAMILY, screen, declaredTarget = { app ->
        if (!PACKAGE_NAME_RE.matches(app)) throw ArgError("app", "must be an Android package name")
        app
    }, targetNote = "the exact package name of the app")

    /**
     * 手机一段跟着打开、列出 App 的工具走;手机那一组收着时不给。
     * 应用访问的规则只在用户禁用了 App(或设置读不出来)时接在后面:名单为空时手机工具不会因它被拒,模型用不着这段。
     */
    override fun sections(env: PromptEnv): List<String> {
        if (!env.isOpen(id) || tools.none { it.verb in SECTION_VERBS && it.name in env.offered }) return emptyList()
        val access = screen.appAccess.current()
        return listOfNotNull(
            env.gate(Prompts.capability(PHONE)),
            Prompts.capability(APP_ACCESS).takeIf { !access.available || access.blocked.isNotEmpty() },
        )
    }

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        dwell.onIdleScroll = { ctx.sessions[id]?.movedByMika() }
        // 2.20:上一次任务留下的屏幕快照会让模型把「上次看到的那一屏」当成现在的事实,
        // 于是「打开X」被答成「已经打开了」而根本不执行。任务开始时清掉,让它自己去看。
        runCatching { ctx.sessions.values.forEach { it.lastSnapshot = null } }
    }

    /** 用户答过话:限制浏览快慢的 App 的屏数重新算(用户答应了接着看)。 */
    override fun onUserAnswered(ctx: ToolContext) = dwell.userAnswered()

    /** App 里的对外动作做成之后,这个 App 不再设屏数上限(成批联系、投递做到 App 自己的上限为止)。 */
    override fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) = dwell.outwardEnd(site, done)

    /**
     * 改动屏幕的动作之前按 App 里的节奏停:此刻在哪个 App、这一屏多少字按模型最近读到的那一屏算。
     * 在 App 里换屏的动作(点、滑、返回、按键、手势)在限制浏览快慢的 App 里到了屏数上限就不做,报 page_limit;打字、清空、滚动、
     * 拨滚轮、打开别的 App 和对外动作本身不拦。接下来的动作不按屏上的位置做(返回、按键、按方向滚)时,停留里可以轻轻滚几下。
     */
    override suspend fun beforeWrite(ctx: ToolContext, verb: Verb?, outward: Boolean): Paced {
        val shownNow = ctx.sessions[id]?.lastSnapshot
        val pkg = shownNow?.packageName
        // P0:屏幕上出现风控信号(验证码/滑动验证/操作频繁/账号异常…)就停,不重试,交回人工
        if (verb != null && (outward || verb in BROWSES)) {
            val text = runCatching { screen.readVisibleText() }.getOrNull()
                ?.joinToString(" ") { it.text } ?: ""
            RiskWatch.hit(text)?.let { signal ->
                runCatching { PacingBudget.onRisk(pkg) }
                return Paced(stop = ToolExecution(buildJsonObject {
                    put("ok", false)
                    put("error", "risk_signal")
                    put("signal", signal)
                    put("recoverable", false)
                    put("message", "屏幕上出现「" + signal + "」:账号可能已被风控。任务已停下,不要重试。请告诉用户需要人工处理(完成验证或等一段时间)。")
                }))
            }
        }
        // P1:按 App 的令牌桶与日配额限速;等待带随机抖动,避免机器式固定节奏
        if (pkg != null && verb != null) {
            val kind = when {
                outward -> PacingBudget.Kind.OUTWARD
                verb in BROWSES -> PacingBudget.Kind.WRITE
                else -> PacingBudget.Kind.READ
            }
            when (val v = PacingBudget.acquire(pkg, kind)) {
                is PacingBudget.Verdict.Wait -> return Paced(waitMs = v.ms)
                is PacingBudget.Verdict.Deny -> return Paced(stop = ToolExecution(buildJsonObject {
                    put("ok", false)
                    put("error", "rate_limited")
                    put("recoverable", false)
                    put("message", v.reason)
                }))
                PacingBudget.Verdict.Ok -> Unit
            }
        }
        if (!dwell.paced) return Paced.NONE
        val shown = ctx.sessions[id]?.lastSnapshot
        return try {
            val d = dwell.before(shown?.packageName, shown?.let(::textChars) ?: 0, gate = !outward && verb in BROWSES,
                port = screen.takeIf { verb in IDLE_BEFORE })
            Paced(d.waitMs, d.idleScrolls)
        } catch (e: DwellStop) {
            Paced(stop = dwellStopped(e))
        }
    }

    /** 动作做完:界面大变或换了 App 算换到了新的一屏(往下滚读同一页余下的内容不算进屏数)。 */
    override fun afterWrite(ctx: ToolContext, verb: Verb?, result: JsonObject) {
        if (!dwell.paced) return
        val effect = result["effect"] as? JsonObject
        val kind = EffectKind.of((effect?.get("kind") as? JsonPrimitive)?.contentOrNull)
        val newScreen = kind == EffectKind.Done || kind == EffectKind.PlaceChanged
        val app = (effect?.get("to") as? JsonPrimitive)?.contentOrNull ?: ctx.sessions[id]?.lastSnapshot?.packageName
        dwell.after(app, newScreen, counts = verb != Verb.Scroll)
    }

    /** 再看一眼:此刻手机上那个 App 的界面状态。 */
    override suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? = ctx.sessions[id]?.freshLook(withImage)

    /** 系统命令连着失败了几次;成功一次清零。 */
    var commandFailures = 0

    /** 本任务已提醒过系统命令换回专门工具:之后再做那几类事的命令不执行。 */
    var commandSteered = false

    companion object {
        val KEY = CapabilityKey<PhoneCapability>(PHONE)
        private val SECTION_VERBS = setOf(Verb.LaunchApp, Verb.ListApps)

        /** 应用访问规则那一段(capabilities/app-access.md)。 */
        private const val APP_ACCESS = "app-access"

        /** 在 App 里换屏的动作:受限制浏览快慢的 App 的屏数上限拦。 */
        private val BROWSES = setOf(Verb.Tap, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.PhoneGesture)

        /** 不按屏上的位置做的动作:之前的停留里轻轻滚几下不会让它点偏。 */
        private val IDLE_BEFORE = setOf(Verb.Back, Verb.PressKey, Verb.Scroll)

        /** 一屏上给人看的字数(输入框里的字、提示语不算)。 */
        internal fun textChars(s: ScreenSnapshot): Int =
            s.elements.filter { !it.editable && !it.hint }.sumOf { it.name.codePointCount(0, it.name.length) }

        /** 手机一组可能提供的全部工具。 */
        fun tools(): List<AgentTool> = PhoneGroup.tools + PhoneAppAction(PhoneGroup.tools)
    }
}

/** Serialize every phone tool across concurrently running tasks. */
private class SerializedPhoneTool(private val inner: AgentTool) : AgentTool by inner {
    override suspend fun execute(a: com.wangzan101.mika.core.tool.Args, ctx: ToolContext): ToolExecution =
        PhoneDeviceLock.withLock { inner.execute(a, ctx) }
}

/** Shared by top-level phone tools and composite phone_run sub-actions. */
internal object PhoneDeviceLock {
    private val mutex = Mutex()
    private object Hold : AbstractCoroutineContextElement(Key) {
        object Key : CoroutineContext.Key<Hold>
    }

    suspend fun <T> withLock(block: suspend () -> T): T {
        if (currentCoroutineContext()[Hold.Key] != null) return block()
        return mutex.withLock { withContext(Hold) { block() } }
    }
}

/** 本任务的手机能力。 */
internal val ToolContext.phone: PhoneCapability get() = this[PhoneCapability.KEY]!!
