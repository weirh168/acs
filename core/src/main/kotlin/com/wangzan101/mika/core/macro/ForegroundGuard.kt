package com.wangzan101.mika.core.macro

/**
 * 动手前先确认「前台是不是我要操作的那个 App」。
 *
 * ## 为什么这条要单独成文
 *
 * 真机上吃过一次亏：准备长按删一条短信，按下去的**那一瞬间**前台已经不是短信 App
 * （系统把别的 App 切了上来），于是这一下点在了别处——要删的没删掉，还差点
 * 在另一个 App 的登录页上乱点。
 *
 * 自动化的风险不在于"点错按钮"，而在于**根本不在正确的界面上还继续点**。
 * 所以每做一次输入动作之前都要重新问一遍：还是那个 App 吗？
 *
 * 判定故意保守：
 *
 * ```
 * 前台为空（读不到）      → Unknown  → 不动手
 * 前台不是目标包          → WrongApp → 不动手
 * 前台是目标包            → Ok       → 可以动手
 * ```
 */
object ForegroundGuard {

    enum class Verdict {
        /** 前台就是目标 App，可以动手。 */
        Ok,

        /** 前台是别的 App（或系统界面）。 */
        WrongApp,

        /** 读不到前台（无障碍没连、界面正在切换）。 */
        Unknown,
    }

    data class Check(val verdict: Verdict, val actual: String?, val expected: String) {
        val canAct: Boolean get() = verdict == Verdict.Ok

        /** 给人看的一句话；能动手时为空串。 */
        fun reason(): String = when (verdict) {
            Verdict.Ok -> ""
            Verdict.Unknown -> "读不到前台是哪个 App，不敢动手"
            Verdict.WrongApp -> "前台变成了「${actual.orEmpty()}」，不是「$expected」，已停手"
        }
    }

    /**
     * 前台包名与目标包名是否同一个 App。
     *
     * 只比包名、不做模糊匹配：分身/克隆包名不同就是不同的进程，不能当成同一个。
     */
    fun check(expected: String, current: String?): Check {
        val want = expected.trim()
        val got = current?.trim()?.takeIf { it.isNotEmpty() }
        if (want.isEmpty()) return Check(Verdict.Unknown, got, want)
        if (got == null) return Check(Verdict.Unknown, null, want)
        // 系统弹出的对话框/权限框不属于目标 App，同样要停手
        val verdict = if (got == want) Verdict.Ok else Verdict.WrongApp
        return Check(verdict, got, want)
    }

    /** 系统级界面（权限框、选择器、输入法），出现在它们上面时一律不能动手。 */
    fun isSystemOverlay(pkg: String?): Boolean {
        val p = pkg?.trim().orEmpty()
        if (p.isEmpty()) return false
        return p.startsWith("com.android.systemui") ||
            p.startsWith("com.hihonor.android.internal.app") ||
            p.startsWith("com.huawei.android.internal.app") ||
            p.startsWith("com.huawei.systemmanager") ||
            p.startsWith("com.android.permissioncontroller") ||
            p.contains("inputmethod") ||
            p.startsWith("android")
    }
}
