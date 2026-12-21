package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.core.run.PluginToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject

/** 读取全局插件 manifest 里的自定义工具声明；每次任务刷新都重读，支持热更新。 */
object PluginToolFiles {
    private val idRe = Regex("^[a-z][a-z0-9-]{0,39}$")
    private val toolRe = Regex("^[a-z][a-z0-9_]{0,39}$")

    fun list(context: Context): List<PluginToolSpec> {
        val dir = java.io.File(SandboxDirs(context).rootfs, "opt/mika/plugins")
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isDirectory }
            ?.flatMap { pkg ->
                val file = java.io.File(pkg, "plugin.json")
                if (!file.isFile) return@flatMap emptyList()
                runCatching {
                    val raw = JSONObject(file.readText(Charsets.UTF_8))
                    val id = raw.optString("id").takeIf { idRe.matches(it) } ?: return@flatMap emptyList()
                    val declaredPerms = raw.optJSONArray("permissions")?.let { arr ->
                        (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
                    } ?: emptyList()
                    val arr = raw.optJSONArray("tools")
                    val declared = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
                        val t = arr?.optJSONObject(i) ?: return@mapNotNull null
                        val name = t.optString("name").takeIf { toolRe.matches(it) } ?: return@mapNotNull null
                        val permissionRequired = t.optJSONArray("permissions")?.let { a ->
                            (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }
                        } ?: declaredPerms
                        if (!PluginPermissions.isGranted(context, id, permissionRequired)) return@mapNotNull null
                        val desc = t.optString("description", "").trim().ifEmpty { "Plugin tool $name" }
                        val schema = t.optJSONObject("schema") ?: t.optJSONObject("input_schema")
                            ?: JSONObject().put("type", "object").put("properties", JSONObject())
                        val obj = Json.parseToJsonElement(schema.toString()).jsonObject
                        val properties = obj["properties"]?.jsonObject?.mapValues { it.value as JsonObject } ?: emptyMap()
                        val required = obj["required"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                            .filter { it in properties }
                        PluginToolSpec(
                            name = "plugin_${id.replace('-', '_')}_$name",
                            description = desc,
                            properties = properties,
                            required = required,
                            pluginId = id,
                            toolName = name,
                            timeoutSec = (t.optInt("timeout_ms", 10_000) / 1000).coerceIn(1, 600),
                            permissions = permissionRequired,
                            risk = t.optString("risk", "write").takeIf { it == "read" || it == "write" } ?: "write",
                        )
                    }
                    val host = raw.optJSONObject("host")
                    val hostSpecs = (0 until (host?.optJSONArray("services")?.length() ?: 0)).flatMap { si ->
                        val svc = host?.optJSONArray("services")?.optJSONObject(si) ?: return@flatMap emptyList()
                        val service = svc.optString("name").takeIf { toolRe.matches(it) } ?: return@flatMap emptyList()
                        val methods = svc.optJSONArray("methods") ?: return@flatMap emptyList()
                        (0 until methods.length()).mapNotNull { mi ->
                            val m = methods.optJSONObject(mi) ?: return@mapNotNull null
                            val method = m.optString("name").takeIf { toolRe.matches(it) } ?: return@mapNotNull null
                            val permissionRequired = m.optJSONArray("permissions")?.let { a ->
                                (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }
                            } ?: declaredPerms
                            if (!PluginPermissions.isGranted(context, id, permissionRequired)) return@mapNotNull null
                            val schema = m.optJSONObject("input_schema") ?: JSONObject().put("type", "object").put("properties", JSONObject())
                            val obj = Json.parseToJsonElement(schema.toString()).jsonObject
                            val properties = obj["properties"]?.jsonObject?.mapValues { it.value as JsonObject } ?: emptyMap()
                            val required = obj["required"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty().filter { it in properties }
                            PluginToolSpec(
                                name = "plugin_${id.replace('-', '_')}_${service}_$method",
                                description = m.optString("description", "Host service $service.$method"),
                                properties = properties, required = required,
                                pluginId = id, toolName = "${service}_$method",
                                timeoutSec = (m.optInt("timeout_ms", 10_000) / 1000).coerceIn(1, 600),
                                service = service, method = method,
                                permissions = permissionRequired,
                                risk = m.optString("risk", "write").takeIf { it == "read" || it == "write" } ?: "write",
                            )
                        }
                    }
                    declared + hostSpecs
                }.getOrElse { emptyList() }
            }
            ?.distinctBy { it.name }
            .orEmpty()
    }
}
