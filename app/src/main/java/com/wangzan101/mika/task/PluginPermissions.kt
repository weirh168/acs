package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import org.json.JSONArray
import org.json.JSONObject

data class PluginPermissionEntry(
    val pluginId: String,
    val pluginName: String,
    val permission: String,
    val granted: Boolean,
)

/** 插件权限的宿主侧强制检查；默认只放开只读，其余必须用户显式授权。 */
object PluginPermissions {
    private fun prefs(context: Context) = context.getSharedPreferences("acs_plugin_permissions", Context.MODE_PRIVATE)

    private fun declared(context: Context): Map<String, Pair<String, Set<String>>> {
        val dir = java.io.File(SandboxDirs(context).rootfs, "opt/mika/plugins")
        if (!dir.isDirectory) return emptyMap()
        return dir.listFiles()?.filter { it.isDirectory }?.mapNotNull { pkg ->
            val file = java.io.File(pkg, "plugin.json")
            if (!file.isFile) return@mapNotNull null
            runCatching {
                val obj = JSONObject(file.readText(Charsets.UTF_8))
                val id = obj.optString("id").takeIf { Regex("^[a-z][a-z0-9-]{0,39}$").matches(it) }
                    ?: return@mapNotNull null
                val arr = obj.optJSONArray("permissions")
                val perms = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optString(it)?.takeIf(String::isNotBlank) }.toSet()
                id to (obj.optString("name", id) to perms)
            }.getOrNull()
        }?.toMap().orEmpty()
    }

    private fun allowedByDefault(permission: String) = permission == "workspace_read"

    fun isGranted(context: Context, pluginId: String, required: List<String>): Boolean {
        // 插件必须显式声明权限；未声明的插件默认拒绝，需用户授予 plugin_use。
        val effective = required.ifEmpty { listOf(PLUGIN_USE) }
        val p = prefs(context)
        return effective.all { permission ->
            p.getBoolean("granted:$pluginId:$permission", allowedByDefault(permission))
        }
    }

    fun setGranted(context: Context, pluginId: String, permission: String, granted: Boolean) {
        prefs(context).edit().putBoolean("granted:$pluginId:$permission", granted).apply()
    }

    fun entries(context: Context): List<PluginPermissionEntry> =
        declared(context).flatMap { (id, pair) ->
            pair.second.ifEmpty { setOf(PLUGIN_USE) }.sorted().map { permission ->
                PluginPermissionEntry(id, pair.first, permission, isGranted(context, id, listOf(permission)))
            }
        }

    fun declaredPermissions(context: Context, pluginId: String): List<String> =
        declared(context)[pluginId]?.second?.sorted()?.ifEmpty { listOf(PLUGIN_USE) }.orEmpty()

    const val PLUGIN_USE = "plugin_use"
}
