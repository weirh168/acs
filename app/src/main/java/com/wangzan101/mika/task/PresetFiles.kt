package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import org.json.JSONArray
import org.json.JSONObject

/**
 * ACS-10 P1.5 的全局预设登记表。
 * P1 的 preset_runtime.py 默认写入沙箱全局目录 /opt/mika/presets，
 * 这里从宿主侧 rootfs 读取；UI、任务工具白名单和预设解析共用这一份。
 */
data class PresetOption(
    val id: String,
    val name: String,
    val systemPrompt: String,
    val allowedTools: List<String>,
    val enabled: Boolean = true,
    val isDefault: Boolean = false,
    val linkedPlugins: List<String> = emptyList(),
    val linkedWorkflows: List<String> = emptyList(),
    /** 是否把关联 Host 插件的工具合并进本预设（显式 opt-in）。 */
    val composeHost: Boolean = false,
)

object PresetFiles {
    private val idRe = Regex("^[a-z][a-z0-9-]{0,39}$")

    /** 应用私有目录中的持久预设登记表；升级 APK 时不会被沙箱 rootfs 重置带走。 */
    fun directory(context: Context) = java.io.File(context.filesDir, "presets")

    /** P1 脚本写入沙箱全局目录；首次出现或更新时同步进持久目录。 */
    private fun syncFromRootfs(context: Context) {
        val source = java.io.File(SandboxDirs(context).rootfs, "opt/mika/presets")
        val dest = directory(context)
        if (!source.isDirectory) return
        dest.mkdirs()
        source.listFiles()?.filter { it.isFile && it.name.endsWith(".json") }?.forEach { file ->
            val target = java.io.File(dest, file.name)
            if (!target.exists() || file.lastModified() > target.lastModified()) {
                runCatching { file.copyTo(target, overwrite = true) }
            }
        }
    }

    private fun strings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }

    private fun parse(context: Context, file: java.io.File): PresetOption? {
        if (!file.isFile) return null
        return runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            val id = obj.optString("id").takeIf { idRe.matches(it) } ?: return null
            val prefs = context.getSharedPreferences("acs_presets", Context.MODE_PRIVATE)
            PresetOption(
                id = id,
                name = obj.optString("name", id),
                systemPrompt = obj.optString("system_prompt", ""),
                allowedTools = strings(obj.optJSONArray("allowed_tools")),
                enabled = prefs.getBoolean("enabled:$id", obj.optBoolean("enabled", true)),
                isDefault = obj.optBoolean("default", false),
                linkedPlugins = strings(obj.optJSONArray("plugins")),
                linkedWorkflows = strings(obj.optJSONArray("workflows")),
                composeHost = obj.optBoolean("compose_host", false),
            )
        }.getOrNull()
    }

    fun list(context: Context): List<PresetOption> {
        syncFromRootfs(context)
        val dir = directory(context)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".json") }
            ?.mapNotNull { parse(context, it) }
            ?.sortedWith(compareByDescending<PresetOption> { it.isDefault }.thenBy { it.name })
            .orEmpty()
    }

    fun find(context: Context, id: String): PresetOption? {
        if (!idRe.matches(id)) return null
        syncFromRootfs(context)
        return parse(context, java.io.File(directory(context), "$id.json"))
    }

    fun setEnabled(context: Context, id: String, enabled: Boolean): Boolean {
        if (!idRe.matches(id)) return false
        val file = java.io.File(directory(context), "$id.json")
        // 先写应用私有偏好，即使 rootfs 那一份暂时不可写，UI 和任务运行时也能立即看到状态。
        context.getSharedPreferences("acs_presets", Context.MODE_PRIVATE)
            .edit().putBoolean("enabled:$id", enabled).apply()
        runCatching {
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            obj.put("enabled", enabled)
            file.writeText(obj.toString(2), Charsets.UTF_8)
        }
        // 同步回沙箱那一份，避免 P1 脚本的 resolve 看到旧状态；失败不影响应用内状态。
        runCatching {
            val mirrored = java.io.File(SandboxDirs(context).rootfs, "opt/mika/presets/$id.json")
            if (mirrored.isFile) {
                val obj = JSONObject(mirrored.readText(Charsets.UTF_8))
                obj.put("enabled", enabled)
                mirrored.writeText(obj.toString(2), Charsets.UTF_8)
            }
        }
        return true
    }

    /** Create or update a preset from the settings UI; id is preserved for edits. */
    fun save(
        context: Context,
        id: String,
        name: String,
        systemPrompt: String,
        allowedTools: List<String> = emptyList(),
        linkedPlugins: List<String> = emptyList(),
        linkedWorkflows: List<String> = emptyList(),
        enabled: Boolean = true,
        isDefault: Boolean = false,
        composeHost: Boolean = false,
    ): Boolean {
        if (!idRe.matches(id) || name.isBlank()) return false
        val dest = java.io.File(directory(context), "$id.json")
        val obj = JSONObject()
            .put("id", id)
            .put("name", name.trim())
            .put("system_prompt", systemPrompt.trim())
            .put("allowed_tools", JSONArray(allowedTools.map(String::trim).filter(String::isNotEmpty)))
            .put("plugins", JSONArray(linkedPlugins.map(String::trim).filter(String::isNotEmpty)))
            .put("workflows", JSONArray(linkedWorkflows.map(String::trim).filter(String::isNotEmpty)))
            .put("enabled", enabled)
            .put("default", isDefault)
            .put("compose_host", composeHost)
        return runCatching {
            directory(context).mkdirs()
            dest.writeText(obj.toString(2), Charsets.UTF_8)
            context.getSharedPreferences("acs_presets", Context.MODE_PRIVATE)
                .edit().putBoolean("enabled:$id", enabled).apply()
            val mirrored = java.io.File(SandboxDirs(context).rootfs, "opt/mika/presets/$id.json")
            if (mirrored.isFile) mirrored.writeText(obj.toString(2), Charsets.UTF_8)
            true
        }.getOrDefault(false)
    }

    fun delete(context: Context, id: String): Boolean {
        if (!idRe.matches(id)) return false
        return runCatching {
            java.io.File(directory(context), "$id.json").delete()
            context.getSharedPreferences("acs_presets", Context.MODE_PRIVATE)
                .edit().remove("enabled:$id").apply()
            java.io.File(SandboxDirs(context).rootfs, "opt/mika/presets/$id.json").delete()
            true
        }.getOrDefault(false)
    }

    /** 把预设关联的插件名解析成插件清单里的名称/说明；插件不存在时也写明。 */
    fun pluginSummary(context: Context, conversationId: String, names: List<String>): String {
        if (names.isEmpty()) return ""
        val roots = listOf(
            java.io.File(SandboxDirs(context).rootfs, "opt/mika/plugins"),
            java.io.File(SandboxDirs(context).workspace(conversationId), ".acs/plugins"),
        )
        return names.joinToString("\n") { name ->
            val file = roots.map { java.io.File(it, "$name/plugin.json") }.firstOrNull { it.isFile }
                ?: java.io.File(roots.first(), "$name/plugin.json")
            val obj = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
            if (obj == null) "• $name（当前工作区未找到插件）"
            else "• ${obj.optString("name", name)} ($name): ${obj.optString("description", "")}".trimEnd()
        }
    }
}
