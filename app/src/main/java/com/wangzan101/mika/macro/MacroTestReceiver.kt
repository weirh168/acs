package com.wangzan101.mika.macro

import android.content.BroadcastReceiver
import com.wangzan101.mika.task.TriggerRuntime
import android.content.Context
import android.content.Intent
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.task.ReminderLog

/**
 * 手动录制/回放的测试入口,只给 shell 用(清单里要求 DUMP 权限)。
 *
 *   adb shell am broadcast -a com.wangzan101.mika.action.MACRO_TEST -f 0x00000020 \
 *       --es op start --es pkg com.hihonix.calculator
 *   adb shell am broadcast ... --es op stop --es name 加法
 *   adb shell am broadcast ... --es op run --es name 加法
 *   adb shell am broadcast ... --es op list
 *
 * 目的:界面跳转不稳或手机上不好手点时,仍能验证「录下来的是不是人手的坐标和节奏」。
 */
class MacroTestReceiver : BroadcastReceiver() {
override fun onReceive(context: Context, intent: Intent?) {
if (com.wangzan101.mika.BuildConfig.HARDENED) return
if (intent?.action != ACTION) return
        // 模拟伴侣绑定掉线：验证"立刻重新绑定"这条路
        //   --es op companiondrop
        if (intent.getStringExtra("op") == "companiondrop") {
            val pending = goAsync()
            Thread {
                try {
                    val rt = (context.applicationContext as com.wangzan101.mika.MikaApp).calls
                    rt.onCompanionBindingLost("test-hook")
                    note(context, "companiondrop: 已触发 onCompanionBindingLost")
                } catch (t: Throwable) {
                    note(context, "companiondrop 失败: ${t.message}")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // 规则自检：改「机构号是否交给 AI」等开关（避免用界面盲点）
        //   --es op callrules --es institution true|false
        if (intent.getStringExtra("op") == "callrules") {
            val pending = goAsync()
            Thread {
                try {
                    val rt = (context.applicationContext as com.wangzan101.mika.MikaApp).calls
                    val cur = rt.settings.state.value
                    val instRaw = intent.getStringExtra("institution")
                    val next = if (instRaw == null) cur else cur.copy(
                        answerInstitution = instRaw.equals("true", true),
                        institutionTransfer = !instRaw.equals("true", true),
                    )
                    rt.settings.save(next)
                    note(context, "callrules: answerInstitution=${next.answerInstitution} institutionTransfer=${next.institutionTransfer} preset=${next.preset}")
                } catch (t: Throwable) {
                    note(context, "callrules 失败: ${t.message}")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // 通话自检：把"现在到底会不会接、卡在哪"一次性打出来
        //   --es op calldump
        if (intent.getStringExtra("op") == "calldump") {
            val pending = goAsync()
            Thread {
                try {
                    val app = context.applicationContext
                    val rt = (app as com.wangzan101.mika.MikaApp).calls
                    val cfg = rt.settings.state.value
                    val readiness = com.wangzan101.mika.calls.CallReadiness.configReason(cfg)
                    val sb = StringBuilder()
                    sb.append("enabled=").append(cfg.enabled)
                    sb.append(" autoAnswer=").append(cfg.autoAnswer)
                    sb.append(" audioVerified=").append(cfg.audioVerified)
                    sb.append(" preset=").append(cfg.preset)
                    sb.append(" contactsHumanIncoming=").append(cfg.contactsHumanIncoming)
                    sb.append(" answerContacts=").append(cfg.answerContacts)
                    sb.append(" creds=").append(cfg.credentialsConfigured)
                    sb.append(" allowedNumbers=").append(cfg.allowedIncomingNumbers.size)
                    sb.append(" inWindow=").append(com.wangzan101.mika.calls.CallPolicy.inActiveWindow(cfg, System.currentTimeMillis()))
                    sb.append(" pauseMs=").append(com.wangzan101.mika.calls.CallPolicy.autoAnswerPauseRemainingMs(cfg, System.currentTimeMillis()))
                    sb.append(" answersSome=").append(com.wangzan101.mika.calls.CallPolicy.answersSomeCallers(cfg))
                    // 各类号码开关 + 机构号转接 + 黑名单数量
                    sb.append(" | strangers=").append(cfg.answerStrangers)
                    sb.append(" hidden=").append(cfg.answerHidden)
                    sb.append(" repeat=").append(cfg.answerRepeat)
                    sb.append(" intl=").append(cfg.answerInternational)
                    sb.append(" spam=").append(cfg.answerSpam)
                    sb.append(" institutionTransfer=").append(cfg.institutionTransfer)
                    sb.append(" answerInstitution=").append(cfg.answerInstitution)
                    sb.append(" blockedNumbers=").append(cfg.blockedIncomingNumbers.size)
                    // 运行时那道门:助手/通知/音频
                    val st = rt.state.value
                    sb.append(" || rt.autoAnswerReady=").append(st.autoAnswerReady)
                    sb.append(" audioReady=").append(st.audioReady)
                    sb.append(" shellConnected=").append(st.shellConnected)
                    sb.append(" notificationsAvailable=").append(st.notificationsAvailable)
                    sb.append(" standbyRunning=").append(st.backgroundStandbyRunning)
                    sb.append(" standbyBlocked=").append(st.backgroundStandbyBlockedReason ?: "-")
                    sb.append(" blockedReason=").append(st.autoAnswerBlockedReason ?: "-")
                    // 内置助手（shell）到底什么状态：这是现在唯一卡住的地方
                    runCatching {
                        val phone = com.wangzan101.mika.cap.phone.PhoneServices.of(app)
                        val control = phone.shellControl
                        sb.append(" || shell.status=").append(control.status.value)
                        sb.append(" shell.paired=").append(control.paired)
                        sb.append(" hub.shell=").append(app.phone.hub.shell.value != null)
                    }.onFailure { sb.append(" || shell.state读取失败=").append(it.message) }
                    sb.append(" configReason=").append(readiness ?: "OK")
                    note(context, "calldump: $sb")
                    android.util.Log.i("MIKA-CALL", "calldump: $sb")
                } catch (t: Throwable) {
                    note(context, "calldump 失败: ${t.message}")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // 交接流水（助手/无线调试这一路的状态变化）导到最后几行里
        //   --es op handoff
        if (intent.getStringExtra("op") == "handoff") {
            val pending = goAsync()
            Thread {
                try {
                    val app = context.applicationContext as com.wangzan101.mika.MikaApp
                    val lines = app.phone.handoffTail(120)
                    note(context, "handoff(${lines.size}): " + lines.joinToString(" | "))
                } catch (t: Throwable) {
                    note(context, "handoff 失败: ${t.message}")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // 发一条与定时提醒同样式的通知,验证通知图标与通道
        //   --es op notif
        if (intent.getStringExtra("op") == "notif") {
            val pending = goAsync()
            Thread {
                try {
                    val app = context.applicationContext
                    val nm = app.getSystemService(android.app.NotificationManager::class.java)
                    com.wangzan101.mika.task.TaskService.ensureChannels(app)
                    val n = android.app.Notification.Builder(app, com.wangzan101.mika.task.TaskService.CHANNEL_RESULT)
                        .setSmallIcon(com.wangzan101.mika.R.drawable.ic_notification)
                        .setContentTitle(app.getString(com.wangzan101.mika.R.string.trigger_reminder))
                        .setContentText("图标测试")
                        .setAutoCancel(true)
                        .build()
                    nm.notify(990001, n)
                    note(context, "notif: posted")
                } catch (t: Throwable) {
                    note(context, "notif 失败: ${t.message}")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // 撤掉上面的测试通知
        //   --es op notifcancel
        if (intent.getStringExtra("op") == "notifcancel") {
            runCatching { context.getSystemService(android.app.NotificationManager::class.java).cancel(990001) }
            note(context, "notifcancel: done")
            return
        }
        // 测试用：建一条带判据的计划 / 删掉它（验证列表上的判据标记）
        //   --es op planadd --es goal "..." --es criteria "file:/sdcard/a.md" --ei inMinutes 30
        //   --es op planrm --es id <id>
        if (intent.getStringExtra("op") == "planadd") {
            val pending = goAsync()
            Thread {
                try {
                    val goal = intent.getStringExtra("goal").orEmpty().ifBlank { "测试计划" }
                    val criteria = intent.getStringExtra("criteria")
                    val inMin = intent.getIntExtra("inMinutes", 30).toLong()
                    val id = java.util.UUID.randomUUID().toString()
                    val def = com.wangzan101.mika.core.trigger.TriggerDefinition(
                        id = id,
                        threadId = "test-plan-" + System.currentTimeMillis(),
                        goal = goal,
                        nextAtMs = System.currentTimeMillis() + inMin * 60_000,
                        criteria = criteria,
                        source = com.wangzan101.mika.core.trigger.TriggerSource.User,
                    )
                    TriggerRuntime.schedule(context.applicationContext, def)
                    note(context, "planadd: id=$id criteria=$criteria")
                } catch (e: Throwable) {
                    note(context, "planadd 失败: " + e.message)
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        if (intent.getStringExtra("op") == "planrm") {
            val id = intent.getStringExtra("id").orEmpty()
            Thread {
                runCatching { TriggerRuntime.remove(context.applicationContext, id) }
                note(context, "planrm: id=$id")
            }.start()
            return
        }
        // 判据自检：--es op criteria --es kind file|alarm|screen
        //   file:   --es path /sdcard/x.md --ei minBytes 1
        //   alarm:  --ei hour 7 --ei minute 30
        //   screen: --es label "发送"
        if (intent.getStringExtra("op") == "criteria") {
            val kind = intent.getStringExtra("kind").orEmpty()
            val criteria = when (kind) {
                "file" -> com.wangzan101.mika.core.macro.Criteria.FileExists(
                    intent.getStringExtra("path").orEmpty(),
                    intent.getIntExtra("minBytes", 1).toLong(),
                )
                "filehash" -> com.wangzan101.mika.core.macro.Criteria.FileHash(
                    intent.getStringExtra("path").orEmpty(),
                    intent.getStringExtra("prefix").orEmpty(),
                )
                "alarm" -> com.wangzan101.mika.core.macro.Criteria.Alarm(
                    intent.getIntExtra("hour", -1),
                    intent.getIntExtra("minute", -1),
                )
                "screen" -> com.wangzan101.mika.core.macro.Criteria.ScreenNode(
                    intent.getStringExtra("label").orEmpty(),
                )
                else -> {
                    note(context, "criteria: 不认识的 kind=$kind")
                    return
                }
            }
            val pending = goAsync()
            Thread {
                try {
                    val report = CriteriaProbe.check(context.applicationContext, criteria)
                    note(context, "criteria: ${report.verdict} ${report.detail}")
                    android.util.Log.i("MIKA-CRITERIA", "${report.verdict} ${report.detail}")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // 发短信演练（验证副作用判据）：先由调用方把写信页打开并预填
        //   adb shell am start -a android.intent.action.SENDTO -d "smsto:号码" --es sms_body "正文"
        //   adb shell am broadcast ... --es op smssend --es to 185 7745 8585 --es expect "正文"
        if (intent.getStringExtra("op") == "smssend") {
            val to = intent.getStringExtra("to").orEmpty()
            val expect = intent.getStringExtra("expect").orEmpty()
            val pending = goAsync()
            Thread {
                try {
                    val verdict = kotlinx.coroutines.runBlocking {
                        SmsSendDrill.run(context.applicationContext, to, expect)
                    }
                    note(context, "smssend: $verdict")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // 发消息演练：只发到「文件传输助手」（等于发给自己），不碰任何联系人
        //   adb shell am broadcast -a com.wangzan101.mika.action.MACRO_TEST -f 0x00000020 \
        //       --es op wechatsend --es text "自检：$RANDOM"
        if (intent.getStringExtra("op") == "wechatsend") {
            val text = intent.getStringExtra("text").orEmpty()
            val pending = goAsync()
            Thread {
                try {
                    val verdict = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.wechat.WeChatSendDrill.run(context.applicationContext, text)
                    }
                    note(context, "wechatsend: $verdict")
                } finally {
                    pending.finish()
                }
            }.start()
            return
        }
        // 只验「终局比对 + 失败样本」这一条分支：--es op checkoutcome --es expected "甲、乙、丙"
        // 放在 when 前面：这个接收器里已经有一个 "verify"（抖音发布核验），别再抢名字
        if (intent.getStringExtra("op") == "checkoutcome") {
            val a11y = ScreenAccessibility.instance.value
            if (a11y == null) {
                note(context, "checkoutcome: accessibility not running")
                return
            }
            val expected = intent.getStringExtra("expected").orEmpty()
                .split("、", ",").map { it.trim() }.filter { it.isNotEmpty() }
            val seen = MacroReplayer.screenLabels(a11y)
            val report = com.wangzan101.mika.core.macro.MacroOutcome.compare(expected, seen)
            note(context, "checkoutcome: ${report.verdict} ${report.summary()} | seen=${report.seen.joinToString("、")}")
            // 分身用户里外部目录可能不可用，同时打一条 logcat，便于 adb 直接看
            android.util.Log.i("MIKA-MACRO", "checkoutcome: ${report.verdict} ${report.summary()} | seen=${report.seen.joinToString("、")}")
            if (report.verdict != com.wangzan101.mika.core.macro.MacroOutcome.Verdict.PASS) {
                MacroFailureLog.record(
                    context = context,
                    macroId = "checkoutcome",
                    macroName = "自检",
                    packageName = intent.getStringExtra("pkg").orEmpty(),
                    step = null,
                    kind = "outcome",
                    expected = report.expected.joinToString("、"),
                    seen = report.seen.joinToString("、"),
                    note = report.summary(),
                )
            }
            return
        }
        ReminderLog.append(context, "macro test: op=" + intent.getStringExtra("op"))
        when (intent.getStringExtra("op")) {
            "start" -> {
                val pkg = intent.getStringExtra("pkg").orEmpty()
                val dm = context.resources.displayMetrics
                MacroRecorder.start(pkg, dm.widthPixels, dm.heightPixels)
                note(context, "recording $pkg")
            }
            "stop" -> {
                val dm = context.resources.displayMetrics
                val macro = MacroRecorder.stop(intent.getStringExtra("name").orEmpty(), dm.widthPixels, dm.heightPixels)
                if (macro == null) {
                    note(context, "stop: nothing recorded")
                } else {
                    MacroStore.of(context).put(macro)
                    note(context, "saved '${macro.name}' actions=${macro.actions.size}")
                    macro.actions.forEachIndexed { i, a ->
                        note(context, "  #${i + 1} ${macro.describe(a)} delay=${a.delayMs}ms at=(${a.x},${a.y})")
                    }
                }
            }
            "run" -> {
                val name = intent.getStringExtra("name").orEmpty()
                val macro = MacroStore.of(context).find(name).firstOrNull()
                if (macro == null) {
                    note(context, "run: no macro named $name")
                    return
                }
                val a11y = ScreenAccessibility.instance.value
                if (a11y == null) {
                    note(context, "run: accessibility not running")
                    return
                }
                val dm = context.resources.displayMetrics
                // 必须在后台线程跑:回放里要等待人手节奏,占住广播接收器的主线程会 ANR
                val pending = goAsync()
                Thread {
                    try {
                        val result = kotlinx.coroutines.runBlocking {
                            MacroReplayer.run(a11y, macro, dm.widthPixels, dm.heightPixels)
                        }
                        val attempted = result.done > 0
                        MacroStore.of(context).put(
                            macro.copy(
                                lastUsedMs = System.currentTimeMillis(),
                                runs = macro.runs + if (result.ok) 1 else 0,
                                misses = macro.misses + if (!result.ok && attempted) 1 else 0,
                            ),
                        )
                        note(context, "run '${macro.name}' ok=${result.ok} ${result.done}/${result.total} ${result.failure.orEmpty()} ${result.note.orEmpty()}")
                        if (!result.ok || result.note != null) {
                            MacroFailureLog.record(
                                context = context,
                                macroId = macro.id,
                                macroName = macro.name,
                                packageName = macro.packageName,
                                step = result.stoppedAt,
                                kind = if (result.stoppedAt == null) "outcome" else "step",
                                expected = result.expected,
                                seen = result.seen,
                                note = result.failure ?: result.note.orEmpty(),
                            )
                        }
                    } finally {
                        pending.finish()
                    }
                }.start()
            }
            "remove" -> {
                val wanted = intent.getStringExtra("name").orEmpty()
                val macro = MacroStore.of(context).find(wanted).firstOrNull()
                if (macro == null) {
                    note(context, "remove: no macro named $wanted")
                } else {
                    MacroStore.of(context).remove(macro.id)
                    note(context, "removed " + macro.name + " with " + macro.actions.size + " actions")
                }
            }
            // 清掉「用到几次 / 没成几次」的计数(测试和自检会把这两个数刷得很吓人)
            "reset" -> {
                val wanted = intent.getStringExtra("name").orEmpty()
                val macro = MacroStore.of(context).find(wanted).firstOrNull()
                if (macro == null) {
                    note(context, "reset: no macro named $wanted")
                } else {
                    MacroStore.of(context).put(macro.copy(runs = 0, misses = 0))
                    note(context, "reset counters for " + macro.name)
                }
            }
            // 走一次真实的发送入口(等价于用户在对话里发这句话),用来验证零 Token 触发
            "goal" -> {
                val text = intent.getStringExtra("text").orEmpty()
                note(context, "goal: " + text)
                com.wangzan101.mika.task.TaskService.start(context, text)
            }
            "list" -> {
                MacroStore.of(context).all().forEach { m ->
                    note(context, "macro '${m.name}' pkg=${m.packageName} actions=${m.actions.size} runs=${m.runs}")
                }
            }
            // 测试用:直接造一条一步的宏(验证「对不上就停」,不必真的点屏幕上存在的东西)
            "seed" -> {
                val dm = context.resources.displayMetrics
                val label = intent.getStringExtra("label").orEmpty()
                val pkg = intent.getStringExtra("pkg").orEmpty().ifBlank { "com.xingin.xhs" }
                val macro = com.wangzan101.mika.core.macro.Macro(
                    id = MacroStore.newId(),
                    name = intent.getStringExtra("name").orEmpty().ifBlank { "种子" },
                    packageName = pkg,
                    width = dm.widthPixels,
                    height = dm.heightPixels,
                    actions = listOf(
                        com.wangzan101.mika.core.macro.MacroAction(
                            kind = "tap", x = 540, y = 1200, holdMs = 60, label = label, pkg = pkg,
                        ),
                    ),
                    createdAt = System.currentTimeMillis(),
                )
                MacroStore.of(context).put(macro)
                note(context, "seeded " + macro.name + " label=" + label)
            }
            // 小红书每日定时:--es action schedule|run|show|off --ei hour 20 --ei minute 30 --es name 作者 --es text 文案
            "xhsdaily" -> {
                val app = context.applicationContext
                val act = intent.getStringExtra("action") ?: "show"
                val hour = intent.getStringExtra("hour")?.toIntOrNull() ?: intent.getIntExtra("hour", -1)
                val minute = intent.getStringExtra("minute")?.toIntOrNull() ?: intent.getIntExtra("minute", -1)
                val author = intent.getStringExtra("name")
                val text = intent.getStringExtra("text")
                val limit = intent.getStringExtra("limit")?.toIntOrNull() ?: intent.getIntExtra("limit", -1)
                val cur = com.wangzan101.mika.douyin.XhsDaily.config(app)
                when (act) {
                    "schedule" -> {
                        com.wangzan101.mika.douyin.XhsDaily.saveConfig(
                            app,
                            cur.copy(
                                hour = if (hour >= 0) hour else cur.hour,
                                minute = if (minute >= 0) minute else cur.minute,
                                author = author ?: cur.author,
                                text = text ?: cur.text,
                                limit = if (limit > 0) limit else cur.limit,
                                enabled = true,
                            ),
                        )
                        com.wangzan101.mika.douyin.XhsDaily.resetRetries(app)
                        val msg = com.wangzan101.mika.douyin.XhsDaily.schedule(app)
                        com.wangzan101.mika.task.ReminderLog.append(app, "xhsdaily: " + msg)
                        note(context, "xhsdaily: " + msg)
                    }
                    "off" -> {
                        com.wangzan101.mika.douyin.XhsDaily.saveConfig(app, cur.copy(enabled = false))
                        com.wangzan101.mika.douyin.XhsDaily.cancel(app)
                        note(context, "xhsdaily: 已关闭")
                    }
                    "run" -> {
                        Thread {
                            val rep = com.wangzan101.mika.douyin.XhsDaily.runNow(app)
                            com.wangzan101.mika.task.ReminderLog.append(app, "xhsdaily report:\n" + rep)
                        }.start()
                        note(context, "xhsdaily: 立即跑一次")
                    }
                    else -> {
                        com.wangzan101.mika.task.ReminderLog.append(
                            app,
                            "xhsdaily config: enabled=" + cur.enabled + " " + cur.hour + ":" + cur.minute +
                                " author=" + cur.author + " text=" + cur.text + " limit=" + cur.limit,
                        )
                        note(context, "xhsdaily: show")
                    }
                }
            }
            // 小红书:--es action profile|collect|follow|like|comment|pipeline --es name 名字 --es text 文案 --ei limit 30
            "xhs" -> {
                val app = context.applicationContext
                val act = intent.getStringExtra("action") ?: "profile"
                val nm = intent.getStringExtra("name").orEmpty()
                val txt = intent.getStringExtra("text").orEmpty()
                val lim = intent.getStringExtra("limit")?.toIntOrNull() ?: intent.getIntExtra("limit", 30)
                Thread {
                    val msg = kotlinx.coroutines.runBlocking {
                        kotlinx.coroutines.withTimeoutOrNull(150_000) {
                        when (act) {
                            "collect" -> {
                                val r = com.wangzan101.mika.douyin.XhsFlow.collect(app, nm, lim)
                                val sample = r.comments.take(3).joinToString(" / ") { it.user + ":" + it.text.take(20) }
                                "collect ok=" + r.ok + " " + r.notes + " 样例: " + sample
                            }
                            "follow" -> com.wangzan101.mika.douyin.XhsFlow.follow(app, nm).let {
                                "follow ok=" + it.ok + " " + it.summary
                            }
                            "like" -> com.wangzan101.mika.douyin.XhsFlow.like(app).let {
                                "like ok=" + it.ok + " " + it.summary
                            }
                            "comment" -> com.wangzan101.mika.douyin.XhsFlow.comment(app, txt).let {
                                "comment ok=" + it.ok + " " + it.summary
                            }
                            "pipeline" -> com.wangzan101.mika.douyin.XhsPipeline.run(
                                app, nm, txt.ifBlank { null }, doLike = true, limit = lim,
                            ).let { "pipeline ok=" + it.ok + "\n" + it.summary }
                            else -> com.wangzan101.mika.douyin.XhsFlow.openProfile(app, nm).let { p ->
                                if (p == null) "profile 打开失败"
                                else "profile ok name=" + p.name + " redId=" + p.redId +
                                    " 笔记=" + p.notes.size + " 首条=" + (p.notes.firstOrNull()?.title?.take(24) ?: "-")
                            }
                        }
                        } ?: "超时 150 秒没跑完(卡在哪一步看上面 xhs 日志)"
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "xhs result: " + msg)
                }.start()
                note(context, "xhs: " + act)
            }
            // 关注名单新作品追踪:--ei max 5
            "track" -> {
                val app = context.applicationContext
                val max = intent.getStringExtra("max")?.toIntOrNull() ?: intent.getIntExtra("max", 5)
                Thread {
                    val r = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinTrack.run(app, max)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "track result: ok=" + r.ok + "\n" + r.summary)
                }.start()
                note(context, "track: started")
            }
            // 每日定时任务:--es action schedule|run|show|config --ei hour 20 --es video <id> --es text <文案> --ei max 2
            "daily" -> {
                val app = context.applicationContext
                when (intent.getStringExtra("action") ?: "show") {
                    "schedule" -> {
                        val hour = intent.getStringExtra("hour")?.toIntOrNull() ?: intent.getIntExtra("hour", -1)
                        val minute = intent.getStringExtra("minute")?.toIntOrNull() ?: intent.getIntExtra("minute", -1)
                        val video = intent.getStringExtra("video")
                        val text = intent.getStringExtra("text")
                        val max = intent.getStringExtra("max")?.toIntOrNull() ?: intent.getIntExtra("max", -1)
                        val cur = com.wangzan101.mika.douyin.DouyinDaily.config(app)
                        com.wangzan101.mika.douyin.DouyinDaily.saveConfig(
                            app,
                            cur.copy(
                                hour = if (hour >= 0) hour else cur.hour,
                                minute = if (minute >= 0) minute else cur.minute,
                                video = video ?: cur.video,
                                text = text ?: cur.text,
                                max = if (max > 0) max else cur.max,
                                enabled = true,
                            ),
                        )
                        com.wangzan101.mika.douyin.DouyinDaily.resetRetries(app)
                        val msg = com.wangzan101.mika.douyin.DouyinDaily.schedule(app)
                        com.wangzan101.mika.task.ReminderLog.append(app, "daily: " + msg)
                        note(context, "daily: " + msg)
                    }
                    "off" -> {
                        val cur = com.wangzan101.mika.douyin.DouyinDaily.config(app)
                        com.wangzan101.mika.douyin.DouyinDaily.saveConfig(app, cur.copy(enabled = false))
                        com.wangzan101.mika.douyin.DouyinDaily.cancel(app)
                        note(context, "daily: 已关闭")
                    }
                    "run" -> {
                        Thread {
                            val report = com.wangzan101.mika.douyin.DouyinDaily.runNow(app)
                            com.wangzan101.mika.task.ReminderLog.append(app, "daily report:\n" + report)
                        }.start()
                        note(context, "daily: 立即跑一次")
                    }
                    else -> {
                        val c = com.wangzan101.mika.douyin.DouyinDaily.config(app)
                        com.wangzan101.mika.task.ReminderLog.append(
                            app,
                            "daily config: enabled=" + c.enabled + " hour=" + c.hour + ":" + c.minute +
                                " video=" + c.video + " max=" + c.max + " text=" + c.text +
                                " retry=" + c.retryMin + "min/" + c.maxRetries + "次",
                        )
                        note(context, "daily: show")
                    }
                }
            }
            // 一键全流程:采集 → 挖候选 → 关注 → 点赞 → 评论
            //   --es video 视频id  --es max 关注数  --es text 评论文案
            "pipeline" -> {
                val app = context.applicationContext
                val video = intent.getStringExtra("video")
                val max = intent.getStringExtra("max")?.toIntOrNull() ?: intent.getIntExtra("max", 2)
                val text = intent.getStringExtra("text")
                val limit = intent.getStringExtra("limit")?.toIntOrNull() ?: intent.getIntExtra("limit", 30)
                Thread {
                    val r = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinPipeline.run(
                            app, video = video, maxFollow = max, commentText = text, commentLimit = limit,
                            dryComment = intent.getStringExtra("dry") == "1",
                        )
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "pipeline result: ok=" + r.ok + "\n" + r.summary)
                }.start()
                note(context, "pipeline: started")
            }
            // 候选名单批量关注:评论区挖出的人 → 搜索核对 → 关注 → 入名单
            "followcandidates" -> {
                val app = context.applicationContext
                val max = intent.getStringExtra("max")?.toIntOrNull() ?: intent.getIntExtra("max", 3)
                Thread {
                    val r = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinFollowCandidates.run(app, max)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(
                        app, "followcandidates result: ok=" + r.ok + "\n" + r.summary,
                    )
                }.start()
                note(context, "followcandidates: started")
            }
            // 搜名字→进主页→关注:--es name 名字
            "searchfollow" -> {
                val app = context.applicationContext
                val nm = intent.getStringExtra("name").orEmpty()
                Thread {
                    val r = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinSearchFollow.run(app, nm)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(
                        app, "searchfollow result: ok=" + r.ok + " followed=" + r.followed + " " + r.summary,
                    )
                }.start()
                note(context, "searchfollow: started")
            }
            // 关注当前主页上的人:--es name 名字(需要在某人主页上调用)
            "follow" -> {
                val app = context.applicationContext
                val nm = intent.getStringExtra("name").orEmpty()
                Thread {
                    val ok = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinFollow.followOnProfile(app, nm)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "follow result: " + nm + " ok=" + ok)
                }.start()
                note(context, "follow: started")
            }
            // 游走采集:顺着关注列表逐个进主页,盲点第一格,认作者后采评论
            "sweep" -> {
                val app = context.applicationContext
                val per = intent.getStringExtra("per")?.toIntOrNull() ?: intent.getIntExtra("per", 25)
                val max = intent.getStringExtra("max")?.toIntOrNull() ?: intent.getIntExtra("max", 6)
                Thread {
                    val r = kotlinx.coroutines.runBlocking { com.wangzan101.mika.douyin.DouyinSweep.run(app, per, max) }
                    com.wangzan101.mika.task.ReminderLog.append(app, "sweep result: ok=" + r.ok + "\n" + r.summary)
                }.start()
                note(context, "sweep: started")
            }
            // 读关注列表
            "following" -> {
                val app = context.applicationContext
                Thread {
                    val r = kotlinx.coroutines.runBlocking { com.wangzan101.mika.douyin.DouyinFollowing.list(app) }
                    com.wangzan101.mika.task.ReminderLog.append(app, "following result: ok=" + r.ok + "\n" + r.summary)
                }.start()
                note(context, "following: started")
            }
            // 从台账挑候选账号
            "candidates" -> {
                val app = context.applicationContext
                val list = com.wangzan101.mika.douyin.DouyinCandidates.harvest(app)
                com.wangzan101.mika.task.ReminderLog.append(
                    app, "candidates: " + com.wangzan101.mika.douyin.DouyinCandidates.describe(list),
                )
                note(context, "candidates: done")
            }
            // 关注名单:--es watch add|remove|list --es name 名字
            "watch" -> {
                val app = context.applicationContext
                val act = intent.getStringExtra("watch").orEmpty()
                val nm = intent.getStringExtra("name").orEmpty()
                when (act) {
                    "add" -> com.wangzan101.mika.douyin.DouyinWatch.add(app, nm)
                    "remove" -> com.wangzan101.mika.douyin.DouyinWatch.remove(app, nm)
                }
                com.wangzan101.mika.task.ReminderLog.append(
                    app, "watch: " + com.wangzan101.mika.douyin.DouyinWatch.describe(app),
                )
                note(context, "watch: done")
            }
            // 点赞:--es video <id 或链接>
            "like" -> {
                val app = context.applicationContext
                val video = intent.getStringExtra("video").orEmpty()
                Thread {
                    val r = kotlinx.coroutines.runBlocking { com.wangzan101.mika.douyin.DouyinEngage.like(app, video) }
                    com.wangzan101.mika.task.ReminderLog.append(app, "like result: ok=" + r.ok + " " + r.summary)
                }.start()
                note(context, "like: started")
            }
            // 写评论:--es video <id> --es text 内容 --es send 1(缺省 dry-run)
            "comment" -> {
                val app = context.applicationContext
                val video = intent.getStringExtra("video").orEmpty()
                val text = intent.getStringExtra("text").orEmpty()
                val send = intent.getStringExtra("send") == "1"
                Thread {
                    val r = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinEngage.comment(app, video, text, dryRun = !send)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(
                        app, "comment result: ok=" + r.ok + " " + r.summary +
                            (if (r.details.isEmpty()) "" else "\n" + r.details.joinToString("\n")),
                    )
                }.start()
                note(context, "comment: started")
            }
            // 读评论台账:--es video <id>(留空=全部)
            "commentsledger" -> {
                val app = context.applicationContext
                val video = intent.getStringExtra("video")?.takeIf { it.isNotBlank() }
                val limit = intent.getStringExtra("limit")?.toIntOrNull() ?: intent.getIntExtra("limit", 200)
                val text = com.wangzan101.mika.douyin.DouyinComments.ledger(app, video, limit)
                com.wangzan101.mika.task.ReminderLog.append(app, "ledger:\n" + text)
                note(context, "commentsledger: done")
            }
            // 采集评论区:--es video <id 或链接> --ei limit 100
            "readcomments" -> {
                val app = context.applicationContext
                val video = intent.getStringExtra("video").orEmpty()
                val limit = intent.getStringExtra("limit")?.toIntOrNull() ?: intent.getIntExtra("limit", 100)
                Thread {
                    val r = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinComments.run(app, video, limit)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(
                        app,
                        "readcomments result: ok=" + r.ok + " total=" + r.total + " collected=" + r.collected +
                            " ledger=" + r.ledger + "\n" + r.notes.joinToString("\n") +
                            "\nquality=" + (r.quality?.let { it.meaningful.toString() + "/" + it.total + " ratio=" + String.format("%.2f", it.ratio) + " low=" + it.low } ?: "-") +
                            "\n" + r.sample.joinToString("\n") { "- " + it.user + ": " + it.text },
                    )
                }.start()
                note(context, "readcomments: started")
            }
            // 批量删作品:--es keyword 关键词 --es count 最多几条 --es dry 1=只看不删
            "batchdel" -> {
                val app = context.applicationContext
                val kw = intent.getStringExtra("keyword").orEmpty()
                val cnt = intent.getStringExtra("count")?.toIntOrNull() ?: 2
                val dry = intent.getStringExtra("dry") == "1"
                Thread {
                    val r = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinBatchDelete.run(app, kw, cnt, dry)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(
                        app,
                        "batchdel result: matched=" + r.matched + " deleted=" + r.deleted + "\n" + r.notes.joinToString("\n"),
                    )
                }.start()
                note(context, "batchdel: started")
            }
            // 只导航:把抖音停在「我 → 作品」,不碰删除
            "openworks" -> {
                val app = context.applicationContext
                Thread {
                    val msg = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinOpenWorks.open(app)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "openworks result: " + msg)
                }.start()
                note(context, "openworks: started")
            }
            // 无障碍点击一次:--ei x 100 --ei y 100(adb 的 input tap 会被抖音视频页过滤)
            "tapx" -> {
                val app = context.applicationContext
                val x = intent.getIntExtra("x", -1)
                val y = intent.getIntExtra("y", -1)
                Thread {
                    val a11y = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value
                    if (a11y == null) {
                        com.wangzan101.mika.task.ReminderLog.append(app, "tapx: 无障碍没连上")
                    } else {
                        kotlinx.coroutines.runBlocking {
                            runCatching { a11y.taps(0, x.toFloat(), y.toFloat(), 1, 60, 0) }
                        }
                        com.wangzan101.mika.task.ReminderLog.append(app, "tapx: ($x,$y)")
                    }
                }.start()
                note(context, "tapx: started")
            }
            // 删除作品:--es keyword 关键词 --es count 最多几条 --es dry 1=只看不删
            "delwork" -> {
                val app = context.applicationContext
                val kw = intent.getStringExtra("keyword").orEmpty()
                val cnt = intent.getStringExtra("count")?.toIntOrNull() ?: 2
                val dry = intent.getStringExtra("dry") == "1"
                Thread {
                    val r = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinDeleteWork.run(app, kw, cnt, dry)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(
                        app,
                        "delwork result: matched=" + r.matched + " deleted=" + r.deleted + "\n" + r.notes.joinToString("\n"),
                    )
                }.start()
                note(context, "delwork: started")
            }
            // 调试:把当前界面的无障碍节点(文字/描述/类名/坐标)打到日志
            "settext" -> {
                // 往当前界面里第一个可编辑输入框写文本（中文 adb input text 写不了，只能走无障碍 ACTION_SET_TEXT）
                val app = context.applicationContext
                val txt = intent.getStringExtra("text") ?: ""
                val pkgHint = intent.getStringExtra("pkg")
                Thread {
                    val a11y = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value
                    if (a11y == null) {
                        com.wangzan101.mika.task.ReminderLog.append(app, "settext: 无障碍没连上")
                        return@Thread
                    }
                    val root = a11y.rootInActiveWindow
                    if (root == null) {
                        com.wangzan101.mika.task.ReminderLog.append(app, "settext: 没有活动窗口")
                        return@Thread
                    }
                    // 先找聚焦的输入框，找不到就广度优先找第一个 editable
                    fun findEditable(n: android.view.accessibility.AccessibilityNodeInfo?, d: Int): android.view.accessibility.AccessibilityNodeInfo? {
                        if (n == null || d > 20) return null
                        if (n.isEditable) return n
                        for (i in 0 until n.childCount) {
                            val f = findEditable(n.getChild(i), d + 1)
                            if (f != null) return f
                        }
                        return null
                    }
                    val target = root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
                        ?.takeIf { it.isEditable && (pkgHint == null || it.packageName == pkgHint) }
                        ?: findEditable(root, 0)
                    if (target == null) {
                        com.wangzan101.mika.task.ReminderLog.append(app, "settext: 界面上没有输入框")
                        return@Thread
                    }
                    val args = android.os.Bundle()
                    args.putCharSequence(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, txt)
                    val ok = target.performAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    com.wangzan101.mika.task.ReminderLog.append(
                        app, "settext pkg=${target.packageName} ok=$ok text=${txt.take(40)}")
                }.start()
            }
            "dumptree" -> {
                val app = context.applicationContext
                Thread {
                    val a11y = com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility.instance.value
                    if (a11y == null) {
                        com.wangzan101.mika.task.ReminderLog.append(app, "dumptree: 无障碍没连上")
                    } else {
                        val root = a11y.rootInActiveWindow
                        val sb = StringBuilder("dumptree pkg=" + (root?.packageName ?: "?") + "\n")
                        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, d: Int) {
                            if (n == null || d > 14) return
                            val t = n.text?.toString()?.trim().orEmpty()
                            val c = n.contentDescription?.toString()?.trim().orEmpty()
                            if (t.isNotEmpty() || c.isNotEmpty()) {
                                val r = android.graphics.Rect()
                                n.getBoundsInScreen(r)
                                sb.append("  d").append(d)
                                    .append(" [").append(n.className?.toString()?.substringAfterLast('.') ?: "?")
                                    .append("] t=").append(t.take(24))
                                    .append(" c=").append(c.take(20))
                                    .append(" @").append(r.left).append(",").append(r.top)
                                    .append("-").append(r.right).append(",").append(r.bottom)
                                    .append(if (n.isClickable) " clickable" else "")
                                    .append('\n')
                            }
                            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), d + 1)
                        }
                        walk(root, 0)
                        com.wangzan101.mika.task.ReminderLog.append(app, "dumptree:\n" + sb.toString().take(6000))
                    }
                }.start()
                note(context, "dumptree: started")
            }
            // 发布后核对:去抖音「我 → 作品」看有没有标题对得上的作品
            "verify" -> {
                val app = context.applicationContext
                val title = intent.getStringExtra("title").orEmpty()
                Thread {
                    val verdict = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinPublishVerify.verify(app, title)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "verify result: " + verdict)
                    com.wangzan101.mika.douyin.DouyinPublishLog.append(
                        app, title, "", "", "手动核对", verdict,
                    )
                }.start()
                note(context, "verify: started")
            }
            // 抖音 App 内自动发布(测试入口):publish=1 才真点「发作品」
            "apppublish" -> {
                val app = context.applicationContext
                val path = intent.getStringExtra("path").orEmpty()
                val title = intent.getStringExtra("title").orEmpty()
                val doPublish = intent.getStringExtra("publish") == "1"
                Thread {
                    val msg = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinAppPublish.run(app, path, title, doPublish)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "apppublish result: " + msg)
                }.start()
                note(context, "apppublish: started")
            }
            // 抖音分享发布:等价于让模型调 douyin_publish_via_app
            "sharepublish" -> {
                val app = context.applicationContext
                val path = intent.getStringExtra("path").orEmpty()
                val title = intent.getStringExtra("title").orEmpty()
                Thread {
                    val msg = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinSharePublish.run(app, path, title)
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "sharepublish result: " + msg)
                }.start()
                note(context, "sharepublish: started")
            }
            // 抖音自动授权:等价于点设置页里的「自动授权(不用扫码)」
            "autoauth" -> {
                val app = context.applicationContext
                Thread {
                    val ok = kotlinx.coroutines.runBlocking {
                        com.wangzan101.mika.douyin.DouyinAutoAuth.run(app) { step ->
                            com.wangzan101.mika.task.ReminderLog.append(app, "autoauth step: " + step)
                        }
                    }
                    com.wangzan101.mika.task.ReminderLog.append(app, "autoauth result: " + ok)
                }.start()
                note(context, "autoauth: started")
            }
            // 等价于用户点浮条上的「保存」:验证这条路真的会保存
            "chipstop" -> {
                note(context, "chipstop: " + com.wangzan101.mika.macro.MacroRecorder.stopFromChip())
            }
            // 等价于用户点浮条上的「作废」:验证不会留下残骸
            "chipdiscard" -> {
                note(context, "chipdiscard: " + com.wangzan101.mika.macro.MacroRecorder.discardFromChip())
            }
            // 从一段完整的 Macro JSON 导入(用于抢救日志里还留着步骤、但没写进文件的录制)
            "import" -> {
                val raw = intent.getStringExtra("json").orEmpty()
                val parsed = runCatching {
                    kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                        .decodeFromString(com.wangzan101.mika.core.macro.Macro.serializer(), raw)
                }.getOrNull()
                if (parsed == null) {
                    note(context, "import: 解析失败")
                } else {
                    val stored = MacroStore.of(context).put(parsed.copy(id = MacroStore.newId()))
                    note(context, "imported " + stored.name + " actions=" + stored.actions.size)
                }
            }
            "dump" -> {
                val wanted = intent.getStringExtra("name").orEmpty()
                val macro = MacroStore.of(context).find(wanted).firstOrNull()
                if (macro == null) {
                    note(context, "dump: no macro named $wanted")
                } else {
                    note(context, "dump '${macro.name}' pkg=${macro.packageName} size=${macro.width}x${macro.height} actions=${macro.actions.size}")
                    macro.actions.forEachIndexed { i, a ->
                        note(
                            context,
                            "  #${i + 1} ${macro.describe(a)} delay=${a.delayMs}ms hold=${a.holdMs} " +
                                "at=(${a.x},${a.y})->(${a.x2},${a.y2}) pkg=${a.pkg}",
                        )
                    }
                }
            }
        }
    }

    private fun note(context: Context, line: String) = ReminderLog.append(context, line)

    companion object {
        const val ACTION = "com.wangzan101.mika.action.MACRO_TEST"
    }
}
