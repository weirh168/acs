package com.wangzan101.mika.macro

import android.content.Context
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.core.macro.MacroBrief
import com.wangzan101.mika.core.macro.MacroPort
import com.wangzan101.mika.core.macro.MacroRunResult

/**
 * 把手工录制的宏接到模型那边:模型只看到「有哪些录制」,回放完全照人手的坐标和节奏。
 *
 * 回放不看屏幕、不做判断,也不调整节奏——被限流的 App 要的就是「和上次一模一样」。
 */
object MacroRuntime {

    /** 现在最前面的 App;读不到就是 null。 */
    private fun foregroundPackage(a11y: ScreenAccessibility): String? =
        runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    /** 给任务用的端口;宏库为空时返回 null,这两个工具就不装。 */
    fun port(context: Context): MacroPort? {
        val store = MacroStore.of(context)
        if (store.all().isEmpty()) return null
        return object : MacroPort {
            override fun list(): List<MacroBrief> = store.all().map {
                MacroBrief(it.name, it.packageName, it.actions.size, it.runs)
            }

            override suspend fun run(name: String): MacroRunResult {
                val macro = store.find(name).firstOrNull()
                    ?: return MacroRunResult(false, 0, 0, "没有叫「$name」的录制")
                val a11y = ScreenAccessibility.instance.value
                    ?: return MacroRunResult(false, 0, 0, "无障碍没连上,没法回放")
                // 先把录制时那个 App 拉到前台:坐标是按它的界面记的,停在别的 App 上会点错地方。
                // 必须经无障碍服务发起——普通 Service 在后台 startActivity 会被系统拦下(Android 12+)。
                runCatching {
                    context.packageManager.getLaunchIntentForPackage(macro.packageName)?.let { intent ->
                        intent.addFlags(
                            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                        )
                        a11y.startActivity(intent)
                    }
                }.onFailure {
                    com.wangzan101.mika.task.ReminderLog.append(context, "macro launch failed: " + it)
                }
                kotlinx.coroutines.delay(1_000)
                // 等它真的到前台再动手:刚装完 App、系统管家弹窗之类会盖在上面
                // 冷启动一个没在内存里的 App 可能要好几秒,给它 15 秒
                var front = foregroundPackage(a11y)
                var waited = 0L
                while (front != macro.packageName && waited < 15_000L) {
                    kotlinx.coroutines.delay(300)
                    waited += 300
                    front = foregroundPackage(a11y)
                }
                com.wangzan101.mika.task.ReminderLog.append(
                    context,
                    "macro launch: " + macro.packageName + " front=" + (front ?: "?") + " waited=" + waited + "ms",
                )
                if (front != macro.packageName) {
                    return MacroRunResult(
                        false, 0, macro.actions.size,
                        "没能把「${macro.packageName}」拉到前台（现在是「${front ?: "读不到"}」),已停",
                    )
                }
                val dm = context.resources.displayMetrics
                // 不传 beforeStep:对不上就停,把现场交给模型去问用户,不自己硬点
                val result = MacroReplayer.run(a11y, macro, dm.widthPixels, dm.heightPixels)
                // 「没成」只统计**真跑过步骤**却失败的;前台不对/息屏被守卫拦下的不算这条宏的错,
                // 否则计数器会变得没法看(实测被测试钩子刷成「用到 5 次 · 没成 4 次」)。
                val attempted = result.done > 0
                store.put(
                    macro.copy(
                        lastUsedMs = System.currentTimeMillis(),
                        runs = macro.runs + if (result.ok) 1 else 0,
                        misses = macro.misses + if (!result.ok && attempted) 1 else 0,
                    ),
                )
                // 负结果留存：没做成、或做完没到预期，都留一条样本。
                // 这不是日志噪声——同一个坑（按钮改字、多一次弹窗）下次还要踩，
                // 攒下来才能反哺策略。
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
                // 反复失败就别再硬演：直接建议重录（负结果要能指导下一步）
                val advice = if (!result.ok) {
                    MacroFailureLog.repeatAdvice(context, macro.id, macro.misses + 1)
                } else null
                val failure = listOfNotNull(result.failure, advice).joinToString("；").ifEmpty { null }
                return MacroRunResult(
                    result.ok, result.done, result.total, failure,
                    result.stoppedAt ?: 0, result.expected, result.seen, result.blindSteps,
                )
            }
        }
    }
}
