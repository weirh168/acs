package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.SandboxState

/** UI 槽位直接调用 Host service；不经过模型，不暴露任意对象。 */
object PluginHostActions {
    suspend fun run(context: Context, action: PluginUiAction): String {
        if (!action.isHost) return ""
        val required = PluginPermissions.declaredPermissions(context, action.pluginId)
        if (!PluginPermissions.isGranted(context, action.pluginId, required)) {
            return "插件权限未授权：${action.pluginId}"
        }
        return runCatching {
            val sandbox = AndroidSandbox(context, SandboxState.get(context))
            val result = sandbox.run(
                "/workspace",
                listOf(
                    "python3",
                    "/opt/mika/skills/skills/creator/scripts/plugin_runtime.py",
                    "host", "--name", action.pluginId,
                    "--service", action.service,
                    "--method", action.method,
                    "--args-json", action.argsJson,
                ),
                null,
                30_000,
            ) { }
            result.output.trim().ifEmpty { "Host action exit ${result.exitCode}" }
        }.getOrElse { "Host action failed: ${it.message ?: it::class.simpleName}" }
    }
}
