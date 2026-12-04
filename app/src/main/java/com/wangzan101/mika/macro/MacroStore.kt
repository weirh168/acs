package com.wangzan101.mika.macro

import android.content.Context
import com.wangzan101.mika.core.macro.Macro
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * 人手录制的宏,一条一个 json,放在 files/macros/ 下。
 *
 * 全进程一个实例、一把锁;文件读不懂就当没有(开发期格式变了不兼容)。
 */
class MacroStore private constructor(private val dir: File) {

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** 读出来先修一遍坐标:老录制里可能有点到屏外、或从贴边起手的滑动。 */
    fun all(): List<Macro> = synchronized(lock) { load().map { MacroSanitizer.sanitize(it) } }

    fun get(id: String): Macro? = all().firstOrNull { it.id == id }

    /** 先精确同名,再按包含匹配:叫「小红书」和「小红书两滑」是两条不同的录制。 */
    fun find(nameOrPackage: String): List<Macro> {
        val q = nameOrPackage.trim()
        if (q.isEmpty()) return emptyList()
        val macros = all()
        val exact = macros.filter { it.name.equals(q, ignoreCase = true) }
        val loose = macros.filter {
            !it.name.equals(q, ignoreCase = true) &&
                (it.name.contains(q, ignoreCase = true) || it.packageName.equals(q, ignoreCase = true))
        }
        return exact + loose
    }

    fun put(macro: Macro): Macro = synchronized(lock) {
        dir.mkdirs()
        val file = File(dir, macro.id + ".json")
        runCatching { file.writeText(json.encodeToString(Macro.serializer(), macro)) }
        macro
    }

    fun remove(id: String) = synchronized(lock) {
        File(dir, id + ".json").delete()
        Unit
    }

    private fun load(): List<Macro> = dir.listFiles()
        ?.filter { it.extension == "json" }
        ?.mapNotNull { f ->
            runCatching { json.decodeFromString(Macro.serializer(), f.readText()) }.getOrNull()
        }
        ?.sortedByDescending { it.lastUsedMs.coerceAtLeast(it.createdAt) }
        .orEmpty()

    companion object {
        const val DIR = "macros"

        @Volatile private var shared: MacroStore? = null

        fun of(context: Context): MacroStore = shared ?: synchronized(this) {
            shared ?: MacroStore(File(context.applicationContext.filesDir, DIR)).also { shared = it }
        }

        fun newId(): String = UUID.randomUUID().toString()
    }
}
