package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import org.json.JSONObject

/** P2：插件只能提交声明式 UI 数据，宿主决定怎么画、能放在哪里。 */
data class PluginUiAction(
    val id: String,
    val slot: String,
    val title: String,
    val subtitle: String = "",
    val prompt: String = "",
    val pluginId: String = "",
    val isHost: Boolean = false,
    val service: String = "",
    val method: String = "",
    val argsJson: String = "{}",
)

object PluginUiFiles {
    private val idRe = Regex("^[a-z][a-z0-9-]{0,39}$")
    private val allowedSlots = setOf("home.actions", "composer.chips", "settings.sections", "detail.sections")
    private val supportedSchema = "acs-ui/1"

    fun list(context: Context): List<PluginUiAction> {
        val dir = java.io.File(SandboxDirs(context).rootfs, "opt/mika/plugins")
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isDirectory }
            ?.flatMap { plugin ->
                val file = java.io.File(plugin, "ui.json")
                if (!file.isFile) return@flatMap emptyList()
                runCatching {
                    val required = PluginPermissions.declaredPermissions(context, plugin.name)
                    if (!PluginPermissions.isGranted(context, plugin.name, required)) return@runCatching emptyList()
                    val obj = JSONObject(file.readText(Charsets.UTF_8))
                    val schema = obj.optString("schema")
                    if (schema.isNotBlank() && schema != supportedSchema) return@runCatching emptyList()
                    val items = obj.optJSONArray("items")
                    val sourceItems = if (items != null) {
                        (0 until items.length()).mapNotNull { items.optJSONObject(it) }
                    } else listOf(obj)
                    sourceItems.mapNotNull { item ->
                        val id = item.optString("id").takeIf { idRe.matches(it) } ?: return@mapNotNull null
                        val slot = item.optString("slot")
                        if (slot !in allowedSlots) return@mapNotNull null
                        val title = item.optString("title", id).trim().ifEmpty { id }
                        val action = item.optString("action")
                        if (action.startsWith("prompt:")) {
                            val prompt = action.removePrefix("prompt:").trim()
                            if (prompt.isEmpty()) return@mapNotNull null
                            PluginUiAction(id, slot, title, item.optString("subtitle", "").trim(), prompt, plugin.name)
                        } else if (action.startsWith("host:")) {
                            val parts = action.removePrefix("host:").split(":")
                            if (parts.size != 2) return@mapNotNull null
                            val service = parts[0].takeIf { Regex("^[a-z][a-z0-9_]{0,39}$").matches(it) }
                                ?: return@mapNotNull null
                            val method = parts[1].takeIf { Regex("^[a-z][a-z0-9_]{0,39}$").matches(it) }
                                ?: return@mapNotNull null
                            PluginUiAction(
                                id, slot, title, item.optString("subtitle", "").trim(),
                                pluginId = plugin.name, isHost = true, service = service, method = method,
                                argsJson = item.optJSONObject("args")?.toString() ?: "{}",
                            )
                        } else return@mapNotNull null
                    }
                }.getOrElse { emptyList() }
            }
            ?.sortedBy { it.title }
            .orEmpty()
    }
}
