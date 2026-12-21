package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import org.json.JSONObject

/** 任务级插件事件；插件在 manifest 的 events 里声明后才收到。 */
object PluginEvents {
    private fun hooks(context: Context): List<Pair<String, Set<String>>> {
        val dir = java.io.File(SandboxDirs(context).rootfs, "opt/mika/plugins")
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { pkg ->
                val file = java.io.File(pkg, "plugin.json")
                if (!file.isFile) return@mapNotNull null
                runCatching {
                    val obj = JSONObject(file.readText(Charsets.UTF_8))
                    val id = obj.optString("id").takeIf { Regex("^[a-z][a-z0-9-]{0,39}$").matches(it) }
                        ?: return@mapNotNull null
                    val arr = obj.optJSONArray("events") ?: return@mapNotNull null
                    id to (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.toSet()
                }.getOrNull()
            }
            .orEmpty()
    }

    suspend fun dispatch(
        context: Context,
        sandbox: AndroidSandbox,
        workspace: String,
        event: String,
        toolName: String? = null,
        toolArgs: String? = null,
    ) {
        if (sandbox.status() !is SandboxStatus.Ready) return
        hooks(context).filter { event in it.second }.forEach { (id, _) ->
            runCatching {
                val argv = mutableListOf(
                    "python3",
                    "/opt/mika/skills/skills/creator/scripts/plugin_runtime.py",
                    "hook", "--name", id, "--event", event,
                )
                if (toolName != null) {
                    argv += listOf("--tool", toolName, "--args-json", toolArgs ?: "{}")
                }
                sandbox.run(
                    workspace,
                    argv,
                    null,
                    5000,
                ) { }
            }
        }
    }
}
