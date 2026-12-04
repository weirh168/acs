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
                // 先把录制时那个 App 拉到前台:坐标是按它的界面记的,停在别的 App 上会点错地方
                runCatching {
                    context.packageManager.getLaunchIntentForPackage(macro.packageName)?.let { intent ->
                        intent.addFlags(
                            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                        )
                        context.startActivity(intent)
                    }
                }
                kotlinx.coroutines.delay(1_500)
                val dm = context.resources.displayMetrics
                // 不传 beforeStep:对不上就停,把现场交给模型去问用户,不自己硬点
                val result = MacroReplayer.run(a11y, macro, dm.widthPixels, dm.heightPixels)
                store.put(
                    macro.copy(
                        lastUsedMs = System.currentTimeMillis(),
                        runs = macro.runs + if (result.ok) 1 else 0,
                        misses = macro.misses + if (result.ok) 0 else 1,
                    ),
                )
                return MacroRunResult(
                    result.ok, result.done, result.total, result.failure,
                    result.stoppedAt ?: 0, result.expected, result.seen, result.blindSteps,
                )
            }
        }
    }
}
