package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import org.json.JSONObject

/** Host Plugin Protocol v1：宿主只接受声明式贡献；执行仍经 Python 插件工具。 */
data class HostContribution(
    val id: String,
    val protocol: String,
    val prompts: List<String>,
    val services: List<String>,
)

object PluginHostFiles {
    private val idRe = Regex("^[a-z][a-z0-9-]{0,39}$")
    const val PROTOCOL = "acs-host/1"

    fun list(context: Context): List<HostContribution> {
        val dir = java.io.File(SandboxDirs(context).rootfs, "opt/mika/plugins")
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { pkg ->
                val file = java.io.File(pkg, "plugin.json")
                if (!file.isFile) return@mapNotNull null
                runCatching {
                    val root = JSONObject(file.readText(Charsets.UTF_8))
                    val host = root.optJSONObject("host") ?: return@mapNotNull null
                    val id = root.optString("id").takeIf { idRe.matches(it) } ?: return@mapNotNull null
                    val protocol = host.optString("protocol")
                    if (protocol != PROTOCOL) return@mapNotNull null
                    val prompts = host.optJSONArray("prompts")?.let { arr ->
                        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
                    }.orEmpty()
                    val services = host.optJSONArray("services")?.let { arr ->
                        (0 until arr.length()).mapNotNull { i ->
                            val o = arr.optJSONObject(i) ?: return@mapNotNull null
                            o.optString("name").takeIf { it.isNotBlank() }
                        }
                    }.orEmpty()
                    HostContribution(id, protocol, prompts, services)
                }.getOrNull()
            }
            .orEmpty()
    }

    /** 预设组合：只取 preset 明确关联的 host 插件，不自动加载其它插件。 */
    fun forPlugins(context: Context, pluginIds: List<String>): List<HostContribution> {
        val ids = pluginIds.toSet()
        return list(context).filter { it.id in ids }
    }
}
