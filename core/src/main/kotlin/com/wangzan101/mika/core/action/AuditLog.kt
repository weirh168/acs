package com.wangzan101.mika.core.action

/**
 * 动作审计流：每一步"要做什么 / 做了什么 / 依据什么 / 结果"。
 *
 * 它同时是两样东西：用户回看"它为什么点了这个"的依据，和事后调试的材料。
 * 一行一条，字段固定，便于 grep 与 diff：
 *   ts step=N name=… danger=L0|L2|L3 ok=1|0 args="…" detail="…"
 */
object AuditLog {
    /** App 层注入写文件；没有注入时什么也不做（单测/预览）。 */
    var sink: ((String) -> Unit)? = null

    /** L2 对外(发送/提交)、L3 不可逆(付款/删除/拨号)，其余 L0/L1 只记不动。 */
    fun dangerOf(tool: String): String = when {
        tool.contains("pay") || tool.contains("delete") || tool.contains("call") ||
            tool.contains("submit") || tool.contains("order") -> "L3"
        tool.contains("send") || tool.contains("post") || tool.contains("share") ||
            tool.contains("publish") || tool.contains("comment") -> "L2"
        tool.contains("tap") || tool.contains("type") || tool.contains("swipe") ||
            tool.contains("scroll") || tool.contains("press") || tool.contains("gesture") -> "L1"
        else -> "L0"
    }

    /** 真实风险等级(来自工具的 declaredRisk)优先于按名字猜。 */
    fun dangerLevel(risk: String): String = when (risk) {
        "Read" -> "L0"
        "Change", "Write" -> "L1"
        "External" -> "L2"
        "Irreversible" -> "L3"
        else -> "L3"  // Unknown 按最危险处理
    }

    fun recordAction(
        step: Int, tool: String, args: String, risk: String, ok: Boolean, detail: String,
        /** 风控严格档(微信/支付宝/小红书/抖音):复盘时一眼看出这一步受最严约束。 */
        strict: Boolean = false,
    ) {
        val fn = sink ?: return
        val line = "ts=" + System.currentTimeMillis() +
            " step=" + step +
            " name=" + tool +
            " danger=" + dangerLevel(risk) +
            (if (ok) " ok=1" else " ok=0") +
            " strict=" + (if (strict) "1" else "0") +
            " basis=\"" + basisOf(redact(args)) + "\"" +
            " args=\"" + clip(redact(args)) + "\"" +
            " detail=\"" + clip(redact(detail)) + "\""
        runCatching { fn(line) }
    }

    fun record(step: Int, tool: String, args: String, ok: Boolean, detail: String) {
        val fn = sink ?: return
        val line = "ts=" + System.currentTimeMillis() +
            " step=" + step +
            " name=" + tool +
            " danger=" + dangerOf(tool) +
            (if (ok) " ok=1" else " ok=0") +
            " basis=\"" + basisOf(redact(args)) + "\"" +
            " args=\"" + clip(redact(args)) + "\"" +
            " detail=\"" + clip(redact(detail)) + "\""
        runCatching { fn(line) }
    }

    /** 依据:动作落在哪个元素/哪个视觉框上。从参数里抽,抽不到就 "-"。 */
    private fun basisOf(args: String): String {
        fun pick(key: String): String {
            val i = args.indexOf(key)
            if (i < 0) return ""
            val s = args.substring(i + key.length)
                .dropWhile { it == '"' || it == '\'' || it == ':' || it == ' ' || it == '[' }
            val end = s.indexOfFirst { it == ',' || it == '}' || it == ']' || it == '"' || it == '\'' }
            return (if (end > 0) s.substring(0, end) else s).trim().take(40)
        }
        val ref = pick("ref")
        val snap = pick("snapshotId")
        val box = pick("box")
        // 目标身份:发消息给谁、发到哪个群、点的是哪个名字。L2 审计靠它判断有没有发错对象。
        val who = listOf("recipient", "to", "name", "label", "text", "target")
            .map { pick(it) }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return listOfNotNull(
            ref.takeIf { it.isNotEmpty() }?.let { "ref=" + it },
            snap.takeIf { it.isNotEmpty() }?.let { "snap=" + it },
            box.takeIf { it.isNotEmpty() }?.let { "box=" + it.replace(" ", "") },
            who.takeIf { it.isNotEmpty() }?.let { "who=" + it },
        ).joinToString(" ").ifEmpty { "-" }
    }

    /** 参数里的密码/令牌/授权值在进入审计文件前统一替换。 */
    private fun redact(s: String): String {
        var out = s
        out = Regex(
            "(?i)(\"(?:password|passwd|secret|token|api[_-]?key|authorization|cookie|keypassword|storepassword)\"\\s*:\\s*)\"[^\"]*\"",
        ).replace(out) { it.groupValues[1] + "***" }
        out = Regex(
            "(?i)((?:password|passwd|secret|token|api[_-]?key|authorization|cookie|keypassword|storepassword)\\s*=\\s*)[^,;&}\\s]+",
        ).replace(out) { it.groupValues[1] + "***" }
        out = Regex(
            "(?i)(--?(?:password|passwd|token|secret|api[_-]?key|authorization|cookie)(?:=|\\s+))[^\\s\"']+",
        ).replace(out) { it.groupValues[1] + "***" }
        out = Regex(
            "(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+",
        ).replace(out) { it.groupValues[1] + " ***" }
        out = Regex(
            "([?&](?:token|access_token|api_key|key|password)=)[^&\\s]+",
            RegexOption.IGNORE_CASE,
        ).replace(out) { it.groupValues[1] + "***" }
        out = Regex(
            "(密码|口令|密钥|令牌)(\\s*(?:是|为|[:：=])\\s*)[^\\s,，;；]+",
        ).replace(out) { it.groupValues[1] + it.groupValues[2] + "***" }
        return out
    }

    /** 参数里可能带密码/验证码:粗剪，只留在日志里够定位的片段。 */
    private fun clip(s: String): String = s.replace('\n', ' ').replace("\"", "'").take(180)
}
