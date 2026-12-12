package com.wangzan101.mika.core.macro

/**
 * 有副作用的动作（发消息 / 发文 / 付款类）的**结果裁决**。
 *
 * ## 为什么比读屏更严
 *
 * 读屏只回答"界面上有没有这行字"。副作用动作不能这么判，三种翻车都很常见：
 *
 * 1. **发出去了但没到**：气泡在、旁边却是红色感叹号 / 「发送失败」被快速刷掉
 * 2. **发给了错的人**：同名联系人、群名相近，气泡长得一模一样
 * 3. **还在路上**：「审核中」「发送中」被当成完成
 *
 * 所以裁决按"证据强度"分层，并且**否定信号一票否决**：
 *
 * ```
 * 有否定信号（发送失败/重发/审核未通过）  → FAILED，哪怕正面的字都在
 * 目标对不上（会话名/作品标题不是那一个）   → WRONG_TARGET，宁可不做也不做错
 * 只有"进行中"的信号（发送中/审核中）      → PENDING，等下一轮再看
 * 正面证据齐且唯一                        → DONE
 * 什么都没看到                             → UNVERIFIED，绝不默认成功
 * ```
 *
 * 最后一条是关键：**没证据 ≠ 成功**。读屏时代最容易犯的错就是把"没看到失败"当成"成功"。
 */
object SideEffectGate {

    enum class Verdict {
        /** 正面证据齐、目标唯一、没有否定信号。 */
        DONE,

        /** 还在路上（发送中/审核中），不算失败也不算完成。 */
        PENDING,

        /** 明确的失败信号（一票否决）。 */
        FAILED,

        /** 完成了，但对象不是要发的那个。 */
        WRONG_TARGET,

        /** 什么都没看到，判不了。绝不当成功。 */
        UNVERIFIED,
    }

    /**
     * 否定信号：出现任意一个就判 [Verdict.FAILED]。
     * 词表故意写窄——宽了会把正常文案也判成失败。
     */
    val NEGATIVE = listOf(
        "发送失败", "发送错误", "未发送", "发送未成功", "重新发送", "点击重发",
        "发布失败", "发布未成功", "审核未通过", "审核不通过", "网络异常", "上传失败",
        "Send failed", "Failed to send", "Not delivered", "Retry",
    )

    /**
     * 进行中信号：只在这些词出现、且没有负面词时判 [Verdict.PENDING]。
     */
    val PENDING_WORDS = listOf("发送中", "上传中", "审核中", "处理中", "Sending", "Uploading", "Pending")

    /**
     * 正面证据：明确表示"已经落地"的信号。
     * 消息类看"已送达/已读"或对方回复；内容类看发布时间。
     */
    val POSITIVE = listOf(
        "已发送", "已送达", "已读", "刚刚", "发布于", "已发布", "审核通过",
        "Sent", "Delivered", "Just now",
    )

    /** 裁决入参。屏幕文字、目标名、以及调用方能拿到的额外证据都塞进来。 */
    data class Signals(
        /** 应该发给谁 / 应该叫什么标题。空表示无法核对对象。 */
        val expectedTarget: String? = null,
        /** 屏幕上出现的候选对象名（会话标题、作品标题…）。 */
        val candidates: List<String> = emptyList(),
        /** 屏幕上所有可见文字（用来找否定/进行中/正面信号）。 */
        val screenTexts: List<String> = emptyList(),
        /** 调用方从别处拿到的确凿证据（接口返回、文件、数据库），优先级最高。 */
        val hardEvidence: List<String> = emptyList(),
    )

    fun judge(s: Signals): Verdict {
        val all = (s.screenTexts + s.candidates + s.hardEvidence)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        // 1) 否定信号一票否决——哪怕正面证据齐也不能算成
        if (all.any { t -> NEGATIVE.any { n -> t.contains(n, ignoreCase = true) } }) {
            return Verdict.FAILED
        }

        // 2) 对象必须唯一对得上；对不上就是发错了人/发错了作品
        val target = s.expectedTarget?.trim().orEmpty()
        if (target.isNotEmpty()) {
            val folded = MacroLabelMatcher.fold(target)
            val hits = s.candidates.count { c -> MacroLabelMatcher.fold(c).contains(folded) }
            when {
                hits == 0 && s.hardEvidence.isEmpty() -> return Verdict.WRONG_TARGET
                hits > 1 -> return Verdict.WRONG_TARGET // 同名多个，分不清就是不能发
            }
        }

        // 3) 不确定是不是还在路上
        if (all.none { t -> POSITIVE.any { p -> t.contains(p, ignoreCase = true) } } &&
            all.any { t -> PENDING_WORDS.any { p -> t.contains(p, ignoreCase = true) } }
        ) {
            return Verdict.PENDING
        }

        // 4) 正面证据：硬证据优先；否则要求屏幕上真看到落地信号
        if (s.hardEvidence.isNotEmpty()) return Verdict.DONE
        if (all.any { t -> POSITIVE.any { p -> t.contains(p, ignoreCase = true) } }) return Verdict.DONE

        // 5) 什么都没看到 —— 不当成功
        return Verdict.UNVERIFIED
    }

    /** 给人看的一句话。 */
    fun describe(v: Verdict): String = when (v) {
        Verdict.DONE -> "已确认完成"
        Verdict.PENDING -> "还在处理中，稍后再看"
        Verdict.FAILED -> "看到失败信号，没成功"
        Verdict.WRONG_TARGET -> "对象对不上，可能发错了，停下"
        Verdict.UNVERIFIED -> "没有任何完成证据，不敢算成功"
    }
}
