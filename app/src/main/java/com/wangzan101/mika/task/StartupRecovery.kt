package com.wangzan101.mika.task

import android.content.Context
import android.util.Log
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.SandboxDirs
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * 进程启动后的恢复入口：沙箱可用时扫描各会话工作区里的 Workflow 状态，
 * 调用 workflow_exec.py recover，并让备份运行时恢复 .acs-old 残留。
 * 确认步骤不会被自动通过。
 */
object StartupRecovery {
    fun start(app: Context) {
        Thread({
            runBlocking(Dispatchers.IO) {
                runCatching {
                    val state = SandboxState.get(app)
                    val sandbox = AndroidSandbox(app, state)
                    var ready: SandboxStatus? = null
                    repeat(3) {
                        if (ready is SandboxStatus.Ready) return@repeat
                        ready = sandbox.awaitReady(10_000)
                    }
                    Log.i("StartupRecovery", "sandbox=$ready")
                    if (ready !is SandboxStatus.Ready) return@runBlocking
                    // Make sure recovery scripts in /opt/mika/skills match this APK.
                    runCatching { sandbox.prepare() }
                    val dirs = SandboxDirs(app)
                    val script = "/opt/mika/skills/skills/creator/scripts/workflow_exec.py"
                    dirs.work.listFiles().orEmpty()
                        .filter { File(it, ".acs/workflows").isDirectory }
                        .forEach { ws ->
                            // openProcess expects a conversation id; dirName() prefixes simple ids with c-.
                            val workspaceId = if (ws.name.startsWith("c-")) ws.name.removePrefix("c-") else ws.name
                            val result = withTimeoutOrNull(20_000) {
                                val process = sandbox.openProcess(
                                    workspaceId,
                                    listOf("python3", script, "recover", "--home", "/workspace/.acs/workflows"),
                                    null,
                                )
                                try {
                                    val out = runCatching { process.stdout.readBytes().decodeToString() }.getOrDefault("")
                                    val err = runCatching { process.stderr.readBytes().decodeToString() }.getOrDefault("")
                                    "out=$out err=$err"
                                } finally {
                                    process.close()
                                }
                            } ?: "timeout"
                            Log.i("StartupRecovery", "workflow ${ws.name}: $result")
                            RecoveryAudit.append(app, "workflow ${ws.name}: $result")
                        }
                    // backup_runtime.py has no per-run state; recover cleans interrupted restores.
                    val backup = "/opt/mika/skills/skills/creator/scripts/backup_runtime.py"
                    val ws = dirs.work.listFiles().orEmpty().firstOrNull { File(it, ".acs").isDirectory } ?: return@runBlocking
                    val backupWorkspace = if (ws.name.startsWith("c-")) ws.name.removePrefix("c-") else ws.name
                    val bp = sandbox.openProcess(backupWorkspace, listOf("python3", backup, "recover"), null)
                    val bout = withTimeoutOrNull(20_000) {
                        runCatching { bp.stdout.readBytes().decodeToString() }.getOrDefault("")
                    } ?: "timeout"
                    Log.i("StartupRecovery", "backup: $bout")
                    RecoveryAudit.append(app, "backup: $bout")
                    bp.close()
                }.onFailure {
                    Log.w("StartupRecovery", "failed", it)
                    RecoveryAudit.append(app, "failed: ${it.message ?: it.javaClass.simpleName}")
                }
            }
        }, "startup-recovery").apply { isDaemon = true; start() }
    }
}
