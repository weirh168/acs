package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.SandboxState

/** 设置页备份入口：直接调用沙箱内的 backup_runtime.py。 */
object BackupActions {
    private const val FILE = "/workspace/ACS-backup.acs"

    data class Preview(
        val count: Int,
        val cipher: String,
        val added: List<String>,
        val missing: List<String>,
        val changed: List<String>,
        val unchanged: Int,
    )

    fun parsePreview(output: String): Preview? = runCatching {
        val json = org.json.JSONObject(output)
        if (!json.optBoolean("ok")) return null
        val diff = json.optJSONObject("diff") ?: return null
        fun list(name: String): List<String> {
            val a = diff.optJSONArray(name) ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }
        }
        Preview(
            count = json.optInt("count"),
            cipher = json.optString("cipher", "none"),
            added = list("added_in_backup"),
            missing = list("missing_in_backup"),
            changed = list("changed"),
            unchanged = diff.optInt("unchanged"),
        )
    }.getOrNull()

    suspend fun run(context: Context, mode: String, password: String = ""): String = runCatching {
        val args = when (mode) {
            "create" -> listOf("create", "--file", FILE)
            "preview" -> listOf("preview", "--file", FILE)
            "restore" -> listOf("restore", "--file", FILE, "--confirm")
            else -> return@runCatching "未知备份操作"
        } + if (password.isNotBlank()) listOf("--password", password) else emptyList()
        val sandbox = AndroidSandbox(context, SandboxState.get(context))
        val result = sandbox.run(
            "/workspace",
            listOf(
                "python3",
                "/opt/mika/skills/skills/creator/scripts/backup_runtime.py",
            ) + args,
            null,
            120_000,
        ) { }
        result.output.trim().ifEmpty { "退出码 ${result.exitCode}" }
    }.getOrElse { "备份操作失败：${it.message ?: it::class.simpleName}" }
}
