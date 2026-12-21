package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.tool.Entry
import com.wangzan101.mika.core.observation.ObsKind
import com.wangzan101.mika.core.observation.Observation
import com.wangzan101.mika.core.prompt.Feedback
import com.wangzan101.mika.core.prompt.Prompts
import com.wangzan101.mika.core.tool.ArgError
import com.wangzan101.mika.core.tool.Args
import com.wangzan101.mika.core.tool.EvidenceLog
import com.wangzan101.mika.core.tool.Risk
import com.wangzan101.mika.core.tool.ToolContext
import com.wangzan101.mika.core.tool.ToolDef
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.uistate.toPx
import com.wangzan101.mika.core.tool.Verb
import com.wangzan101.mika.core.tool.argStr
import com.wangzan101.mika.core.tool.bool
import com.wangzan101.mika.core.tool.int
import com.wangzan101.mika.core.tool.failCode
import com.wangzan101.mika.core.tool.fail
import com.wangzan101.mika.core.tool.ok
import com.wangzan101.mika.core.tool.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import com.wangzan101.mika.core.tool.LinkPolicy
import com.wangzan101.mika.core.uistate.ActionResult
import com.wangzan101.mika.core.uistate.APP_IN_USE_BY_OTHER_TASK
import com.wangzan101.mika.core.uistate.AppWait
import com.wangzan101.mika.core.uistate.action
import com.wangzan101.mika.core.uistate.session

/** 列出、打开手机上的 App:永远作用于手机。 */
internal object ListApps : PhoneTool {
    override val verb = Verb.ListApps
    override val label = "查看已装的 App"
    override val risk = Risk.Read
    override val entry = Entry.Alone
    override val def = ToolDef("phone_list_apps", Prompts.tool("phone_list_apps"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val apps = ctx.phone.screen.listApps()
        // 也装在分身、工作资料一类的另一份用户里的:每一份单列一项,带上打开它要用的 user
        val copies = ctx.phone.screen.appCopies().groupBy { it.packageName }
        val access = ctx.phone.screen.appAccess.current()
        return ok {
            put("apps", JsonArray(apps.flatMap { (p, l) ->
                listOf(buildJsonObject {
                    put("package", p); put("label", l)
                    // false 是默认态,不为每个 App 重复写;这份结果会留在后续每一步的历史里。
                    if (p in access.blocked) put("blocked", true)
                    if (p in access.shareAllowed) put("screenShareAllowed", true)
                }) +
                    copies[p].orEmpty().map { c -> buildJsonObject { put("package", p); put("label", c.label(l)); put("user", c.userId) } }
            }))
        }
    }

    /** 列出的 App 名字不单独作证据,记下来给之后打开 App 的事实用(另一份的名字不记,免得盖掉本来那份的)。 */
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        (r.content["apps"] as? JsonArray)?.forEach { a ->
            val o2 = a as? JsonObject ?: return@forEach
            if ("user" in o2) return@forEach
            val p = (o2["package"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
            (o2["label"] as? JsonPrimitive)?.contentOrNull?.let { log.appLabels[p] = it }
        }
        return emptyList()
    }
}

internal object LaunchApp : PhoneTool {
    override val verb = Verb.LaunchApp
    override val batchable = true
    override val routable = true
    override val label = "打开 App"
    override val risk = Risk.Write
    override val entry = Entry.Opens
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_launch_app", Prompts.tool("phone_launch_app"),
        mapOf(
            "package" to str("Exact package name, e.g. com.example.app."),
            "cold" to bool("Restart the app first (default false)."),
            "user" to int("Only to open another copy of the app (a clone or work-profile copy): the user value of that copy's phone_list_apps entry. Leave out for the main app.", min = 0, max = MAX_USER),
            "wait" to int("Only when another task is using this app: seconds to wait for it to be free, then open it (at most $MAX_WAIT_S). Leave out to get the in-use result at once.", min = 1, max = MAX_WAIT_S),
        ),
        listOf("package"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        val user = a.int("user", 0, MAX_USER)
        val cold = a.bool("cold", false)
        val wait = a.int("wait", 1, MAX_WAIT_S)
        // 只打开列出过的那几份:不在可用的另一份用户里(私密空间、别人的用户、没装)的一律不碰
        if (user != null && ctx.phone.screen.appCopies().none { it.packageName == p && it.userId == user }) {
            return ctx.action(ActionResult.Failed(COPY_NOT_FOUND))
        }
        // 换了 App,之前被拒的付款申报就不是这次的了
        ctx.refusedPay = null
        // 暖启动:要开的 App 已经在前台,就不再拉起一次(省掉开屏,少一轮往返)
        // cold 只在「从没在本任务里打开过」时才真的重启:断点续跑时不会又过一遍开屏
        // 2.19:只有"本次任务里已经打开过"才允许跳过拉起。前台包名在任务屏上可能读到陈旧值,
        // 据此返回 alreadyOpen 会让 App 根本没被拉起,任务却以为完成了(评测里 open 类就是这么漏的)。
        val maySkip = user == null && ctx.appOpened && !cold
        if (maySkip) {
            val front = runCatching { ctx.phone.screen.foregroundPackages() }.getOrNull()
            if (front != null && front.contains(p)) {
                ctx.appOpened = true
                return ToolExecution(buildJsonObject {
                    put("ok", true)
                    put("alreadyOpen", true)
                    put("hint", "已经在 $p 里,接着当前画面做下一步;不要从头重来,也不用再调 open。")
                })
            }
        }
        // 用户自己那块主屏上正开着这个 App:不擅自接管,先问一句
        if (!cold && user == null) {
            val onUser = runCatching { ctx.phone.screen.userForegroundPackages() }.getOrNull()
            if (onUser != null && onUser.contains(p)) {
                return ToolExecution(buildJsonObject {
                    put("ok", false)
                    put("reason", "open_on_user_screen")
                    put("hint", "$p 正开在用户手机的主屏上。不要自己在后台另开一份去操作;先问用户:是在他现在这个界面上继续,还是让 ACS 在后台单独开一份。")
                })
            }
        }
        suspend fun open() = if (user != null) ctx.phone.screen.openAppCopy(p, user, cold) else ctx.phone.screen.openApp(p, cold)
        var opened = open()
        // 别的任务正用着、模型要了等:等它放开再开一次;互相等(谁也等不到)、等到时限仍被占着,照实说
        if (wait != null && opened is ActionResult.Failed && opened.reason == APP_IN_USE_BY_OTHER_TASK) {
            when (ctx.phone.screen.awaitAppFree(p, user, wait * 1_000L)) {
                AppWait.Free -> opened = open()
                AppWait.WouldDeadlock -> return failCode(WAIT_WOULD_DEADLOCK)
                AppWait.TimedOut -> return failCode(WAIT_TIMED_OUT)
                AppWait.Unsupported -> Unit
            }
        }
        val r = ctx.action(opened)
        if (r.content["ok"] != JsonPrimitive(true)) return r
        ctx.appOpened = true
        // 冷启动常见的开屏广告:等一会儿,看到「跳过」就点掉,免得下一步卡在广告页
        if (cold) skipSplash(ctx)
        // 2.16:落地校验。openApp 报成功只代表系统接了这个 Intent,不代表 App 真的到了前台。
        // 没到就再拉一次(评测里 open 类偶发 resumed=False 就是这里漏的)。
        // 2.17:只在"没看到前台"时补拉一次,不因此报失败——foregroundPackages 在任务屏上不一定可信,
        // 报失败会把本来已经打开的 App 判成失败(2.16 的回归就是这么来的)。
        if (user == null && awaitLanding(ctx, p) == Landing.NOT_LANDED) {
            // 2.21:明确看到还停在别的 App 才补拉(冷启动换一条系统路径)
            runCatching { ctx.phone.screen.openApp(p, true) }.getOrNull()?.let { ctx.action(it) }
            // 2.24:冷启动也没落地,走 shell 的 monkey(第三条路径)。系统限流时要的是“换入口”而不是重发。
            if (awaitLanding(ctx, p) == Landing.NOT_LANDED) {
                runCatching {
                    ctx.phone.screen.systemCommand(
                        "monkey -p " + p + " -c android.intent.category.LAUNCHER 1",
                    )
                }
                awaitLanding(ctx, p)
            }
        }
        return unreadable(ctx, p, r)
    }

    /** 落地判定:看得到目标=落地,看得到别的 App=没落地,读不到=未知。 */
    private enum class Landing { LANDED, NOT_LANDED, UNKNOWN }

    // 读不到前台不等于没落地:受限设备/测试替身会返回空,此时补拉只会重复开 App。
    private suspend fun awaitLanding(ctx: ToolContext, pkg: String): Landing {
        var sawOther = false
        repeat(4) {  // 2.25:4×300ms=1.2 秒足够
            val front = runCatching { ctx.phone.screen.foregroundPackages() }.getOrNull()
            if (front != null && front.contains(pkg)) return Landing.LANDED
            if (front != null && front.isNotEmpty()) sawOther = true
            kotlinx.coroutines.delay(300)
        }
        return if (sawOther) Landing.NOT_LANDED else Landing.UNKNOWN
    }

    /** 看到开屏广告的「跳过/关闭广告」就点掉;最多等 8 秒,点不到就算了(不报错)。 */
    private suspend fun skipSplash(ctx: ToolContext) {
        val words = listOf("跳过", "跳过广告", "关闭广告", "跳过开屏")
        repeat(8) {
            val lines = ctx.phone.screen.readVisibleText().orEmpty()
            val hit = lines.firstOrNull { l -> words.any { w -> l.text.trim() == w || l.text.trim().startsWith(w) } }
            if (hit != null) {
                val s = runCatching { ctx.phone.screen.snapshot() }.getOrNull() ?: return
                val cx = (hit.bounds[0] + hit.bounds[2]) / 2
                val cy = (hit.bounds[1] + hit.bounds[3]) / 2
                runCatching { ctx.phone.screen.tapXY(toPx(cx, s.width), toPx(cy, s.height)) }
                kotlinx.coroutines.delay(600)
                return
            }
            kotlinx.coroutines.delay(1_000)
        }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) =
        o.argStr("package")?.let { p -> (o["user"] as? JsonPrimitive)?.contentOrNull?.let { "$p (user $it)" } ?: p }

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        return listOfNotNull(o.argStr("package")?.let { p ->
            val copy = (o["user"] as? JsonPrimitive)?.contentOrNull?.let { "(另一份,用户 $it)" }.orEmpty()
            Observation(ObsKind.Fact, "$name 打开了 $p$copy" + (log.appLabels[p]?.let { "(App 名字「$it」)" } ?: ""), source = PHONE)
        })
    }

    /** 安卓的用户编号上限(UserHandle.PER_USER_RANGE 以内)。 */
    private const val MAX_USER = 99_999
    /** 等别的任务放开 App 最多等几秒:再长不如先做别的,或告诉用户。 */
    const val MAX_WAIT_S = 180
    const val COPY_NOT_FOUND = "copy_not_found"
    const val WAIT_WOULD_DEADLOCK = "app_wait_would_deadlock"
    const val WAIT_TIMED_OUT = "app_wait_timed_out"
}

/**
 * 任务结束时这个 App 留着还是关掉。默认留着(放回后台,停在做完的那一页,下次接着用),结束时正在出声的关掉;
 * 用户说了要它接着放、或做完就关(临时登录一类)时用它标出来。只记下,此刻什么也不动;同一份 App 再标一次以最后一次为准。
 */
internal object AppAfterTask : PhoneTool {
    override val verb = Verb.AppAfterTask
    override val label = "定下 App 做完后留着还是关掉"
    override val risk = Risk.Write
    override val logged = true
    override val def = ToolDef("phone_app_after_task", Prompts.tool("phone_app_after_task"),
        mapOf(
            "package" to str("Exact package name of the app, e.g. com.example.app."),
            "action" to str("keep: leave it running in the background after the task (even if it is playing sound). close: close it when the task ends.", listOf(KEEP, CLOSE)),
            "reason" to str("Why, in a few words (e.g. the user wants the music to keep playing; a one-time sign-in)."),
            "user" to int("Only for another copy of the app (a clone or work-profile copy): the user value of that copy's phone_list_apps entry. Leave out for the main app.", min = 0, max = MAX_USER),
        ),
        listOf("package", "action", "reason"))

    /** 只是记下,不切换在操作的那块屏。 */
    override fun aimAt(o: JsonObject): String? = null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        val action = a.str("action")!!
        if (action != KEEP && action != CLOSE) throw ArgError("action", "must be keep or close")
        val reason = a.str("reason", max = 200)!!.trim()
        val user = a.int("user", 0, MAX_USER)
        val marks = ctx.phone.screen.afterTask ?: return failCode(AFTER_TASK_UNAVAILABLE)
        val previous = marks.mark(p, user, action == KEEP, reason)
        return ok {
            put("package", p)
            user?.let { put("user", it) }
            put("action", action)
            previous?.takeIf { it.keep != (action == KEEP) }?.let { put("replaces", if (it.keep) KEEP else CLOSE) }
            put("hint", Feedback[if (action == KEEP) "after_task.keep" else "after_task.close"])
        }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) =
        listOfNotNull(o.argStr("package"), o.argStr("action")).joinToString(" ").ifEmpty { null }

    const val KEEP = "keep"
    const val CLOSE = "close"
    const val AFTER_TASK_UNAVAILABLE = "after_task_unavailable"
    private const val MAX_USER = 99_999
}

/**
 * 把一段文字分享给一个 App(ACTION_SEND text/plain),在 Mika 的屏上打开它的分享页:收件人、发出都在那一页上点,
 * 这里不发出任何东西。读不到的界面里打不进字时,经分享把字带进去。
 */
internal object ShareText : PhoneTool {
    override val verb = Verb.ShareText
    override val label = "分享文字到 App"
    override val risk = Risk.Write
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef("phone_share_text", Prompts.tool("phone_share_text"),
        mapOf(
            "package" to str("Exact package name of the app to share the text to, e.g. com.example.app."),
            "text" to buildJsonObject { put("type", "string"); put("description", "The text to share, 1-10000 characters."); put("minLength", 1); put("maxLength", 10000) },
            "reason" to str("Optional: why you share it, e.g. the message the user asked to send to a contact."),
            "confirmed" to bool("Set only after the user explicitly confirmed this sensitive App send action."),
        ),
        listOf("package", "text"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        if (p in PROTOCOL_SEND_APPS && !a.bool("confirmed", false)) {
            return fail("confirmation_required", "App 协议 send 属于敏感动作，必须先获得用户确认，再用 confirmed=true 调用。")
        }
        val text = a.str("text", max = 10000)!!
        // 换了 App,之前被拒的付款申报就不是这次的了
        ctx.refusedPay = null
        val r = ctx.action(ctx.phone.screen.shareText(p, text))
        if (r.content["ok"] != JsonPrimitive(true)) return r
        ctx.appOpened = true
        // 系统先问用哪一个(装了两份、分享页不止一个)时提示已经说了怎么选;到了分享页再说下一步
        val opened = if (r.content["chooser"] != null) r else withHint(r, Feedback["share.opened"])
        return unreadable(ctx, p, opened)
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("package")

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        return listOfNotNull(o.argStr("package")?.let { p ->
            Observation(ObsKind.Fact, "$name 打开了 $p 的分享页(还没发出)" + (log.appLabels[p]?.let { "(App 名字「$it」)" } ?: ""), source = PHONE)
        })
    }
}

/** 已知 App 协议的敏感发送入口；通用 type_text 仍需由上层策略约束。 */
private val PROTOCOL_SEND_APPS = setOf(
    "com.tencent.mm",
    "com.ss.android.ugc.aweme",
    "com.xingin.xhs",
    "tv.danmaku.bili",
    "com.eg.android.AlipayGphone",
)

private fun withHint(r: ToolExecution, hint: String): ToolExecution {
    val all = listOfNotNull((r.content["hint"] as? JsonPrimitive)?.content, hint).joinToString(" ")
    return ToolExecution(JsonObject(r.content + ("hint" to JsonPrimitive(all))), changed = r.changed)
}

/** 到了前台却读不到窗口(安全窗口、启动画面……):照实说,免得模型以为没打开又去启动。 */
private suspend fun unreadable(ctx: ToolContext, p: String, r: ToolExecution): ToolExecution {
    val s = ctx.session.peek()
    if (s?.unreadableApp != p || s.elements.any { it.meaningful }) return r
    val reason = com.wangzan101.mika.core.uistate.unreadableReasonOf(s)
    val extra = buildMap<String, kotlinx.serialization.json.JsonElement> {
        put("readable", JsonPrimitive(false))
        reason?.let { put("reason", JsonPrimitive(it)) }
    }
    return withHint(ToolExecution(JsonObject(r.content + extra), changed = r.changed), Feedback.format("unreadable_window", "app" to p))
}
