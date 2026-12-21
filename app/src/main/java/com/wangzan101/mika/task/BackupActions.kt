package com.wangzan101.mika.task

import android.content.Context
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.SandboxState

/** 设置页备份入口：直接调用沙箱内的 backup_runtime.py。 */
object BackupActions {
    private const val FILE = "/workspace/ACS-backup.acs"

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
