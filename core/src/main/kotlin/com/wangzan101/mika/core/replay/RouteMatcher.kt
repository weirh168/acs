package com.wangzan101.mika.core.replay

import com.wangzan101.mika.core.model.Author
import com.wangzan101.mika.core.knowledge.KnowledgeStore
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.Message
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.Role
import com.wangzan101.mika.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** 选中的路线和本次原话里的槽值(按 `{1}`、`{2}` 的顺序)。 */
data class RouteChoice(val route: Route, val slots: List<String>)

/**
 * 任务开始时找一条以往成功的路线:先按 App 与字面相似度取候选,再用一次模型调用(没有候选就不调)选定并抽出槽值。
 * 代码再核一遍:槽值个数要对,且每个都是本次原话里逐字出现的一段。[store] 也供循环更新路线计数。
 */
class RouteMatcher(private val model: ChatModel, val store: RouteStore, private val knowledge: KnowledgeStore?) {

    fun candidates(goal: String, limit: Int = 5): List<Route> {
        val apps = knowledge?.matchTask(goal, Int.MAX_VALUE)?.flatMap { it.packages }?.toSet().orEmpty()
        val g = bigrams(goal)
        return store.all().filter { !it.disabled }
            .map { it to jaccard(g, bigrams(SLOT.replace(it.template, "\u0000"))) }
            .filter { (r, sim) -> sim >= MIN_SIMILARITY || r.packages.any(apps::contains) }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /**
     * 够稳的路线直接选它,不调模型:成功过 [STABLE_SUCCESSES] 次以上、字面够像、
     * 且没有另一条候选比它更像。槽值在本地抽,抽不出来就退回问模型。
     */
    fun direct(goal: String): RouteChoice? {
        val list = candidates(goal)
        if (list.isEmpty()) return null
        val g = bigrams(goal)
        fun sim(r: Route) = jaccard(g, bigrams(SLOT.replace(r.template, "\u0000")))
        val stable = list.firstOrNull { it.successes >= STABLE_SUCCESSES } ?: return null
        val mine = sim(stable)
        if (mine < STABLE_SIMILARITY) return null
        if (list.any { it.id != stable.id && sim(it) >= mine }) return null
        val slots = slotsOf(stable.template, stable.slots, goal) ?: return null
        return RouteChoice(stable, slots)
    }

    /** 按模板就地抽出槽值:模板的固定文字必须原样落在原话里,槽值不能为空、不能重名。 */
    private fun slotsOf(template: String, slots: Int, goal: String): List<String>? {
        if (slots == 0) return if (squash(template) == squash(goal)) emptyList() else null
        val pattern = buildString {
            append("^")
            var i = 0
            for (m in SLOT_N.findAll(template)) {
                append(Regex.escape(template.substring(i, m.range.first)))
                append("(.+?)")
                i = m.range.last + 1
            }
            append(Regex.escape(template.substring(i)))
            append("$")
        }
        val match = runCatching { Regex(pattern).find(goal) }.getOrNull() ?: return null
        val values = match.groupValues.drop(1)
        if (values.size != slots) return null
        if (values.any { it.isBlank() || occurrences(goal, it) != 1 }) return null
        return values
    }

    suspend fun choose(goal: String): RouteChoice? {
        // 够稳的路线直接照着做:不再花一次模型调用去选它
        direct(goal)?.let { return it }
        val list = candidates(goal)
        if (list.isEmpty()) return null
        val text = list.withIndex().joinToString("\n", "用户原话:$goal\n\n做法模板:\n") { (i, r) -> "${i + 1}. ${r.template}" }
        val reply = try {
            withTimeoutOrNull(TIMEOUT_MS) { model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(text)), Author.Mika)), emptyList()) } ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }, list, goal)
    }

    companion object {
        const val MIN_SIMILARITY = 0.3
        /** 成功这么多次就算「稳」:回放前不再问模型。 */
        const val STABLE_SUCCESSES = 3
        /** 稳的路线也要求字面这么像,免得把相似的话当成同一件事。 */
        const val STABLE_SIMILARITY = 0.55
        const val TIMEOUT_MS = 20_000L
        private val SLOT = Regex("\\{\\d+\\}")
        private val SLOT_N = Regex("\\{(\\d+)\\}")

        private fun squash(s: String) = s.filterNot { it.isWhitespace() }

        private fun occurrences(s: String, v: String): Int {
            var n = 0; var i = s.indexOf(v)
            while (i >= 0) { n++; i = s.indexOf(v, i + 1) }
            return n
        }

        val PROMPT: String by lazy { Prompts.role("route_match") }

        internal fun parse(text: String, list: List<Route>, goal: String): RouteChoice? {
            val start = text.indexOf('{'); val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val o = try { Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject } catch (e: Exception) { null } ?: return null
            val pick = o["route"]
            if (pick == null || pick is JsonNull) return null
            val idx = (pick as? JsonPrimitive)?.intOrNull ?: return null
            val route = list.getOrNull(idx - 1) ?: return null
            val slots = (o["slots"] as? JsonArray ?: JsonArray(emptyList())).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull ?: return null }
            if (slots.size != route.slots) return null
            // 每个槽值在原话里恰好出现一次,且把槽值填回模板要正好得到原话:槽的边界和模板的固定文字对齐
            // (「张三」不能从「张三丰」里抠出来)
            if (slots.any { it.isBlank() || occurrences(goal, it) != 1 }) return null
            var unknown = false
            // 槽号大到装不进 Int 的(模板是记录时写的,可能被改坏):当作这条路线对不上,不抛出去
            val filled = SLOT_N.replace(route.template) { m ->
                m.groupValues[1].toIntOrNull()?.let { slots.getOrNull(it - 1) } ?: run { unknown = true; "" }
            }
            if (unknown || squash(filled) != squash(goal)) return null
            return RouteChoice(route, slots)
        }

        /** 字符二元组;占位符(\u0000)切断前后。 */
        internal fun bigrams(s: String): Set<String> =
            s.lowercase().filterNot { it.isWhitespace() }.windowed(2).filter { '\u0000' !in it }.toSet()

        internal fun jaccard(a: Set<String>, b: Set<String>): Double =
            if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size
    }
}
