package com.wangzan101.mika.core.knowledge

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Backup Runtime 的离线自检：AES-256-GCM 加密、错误密码拒绝、预览。 */
class CreatorBackupRuntimeTest {
    private val script = "src/main/resources/skills/creator/scripts/backup_runtime.py"
    private val source = "skills/creator"
    private val scriptRef = "scripts/backup_runtime.py"

    private fun python(): List<String>? {
        for (cmd in listOf(listOf("python"), listOf("python3"), listOf("py", "-3"))) {
            val ok = runCatching {
                val p = ProcessBuilder(cmd + "--version").redirectErrorStream(true).start()
                p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
            }.getOrDefault(false)
            if (ok) return cmd
        }
        return null
    }

    @Test fun backupRuntimeSelftestPasses() {
        val py = python()
        assumeTrue("no python available", py != null)
        val p = ProcessBuilder(py!! + listOf(File(script).path, "selftest"))
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        assertTrue(out, p.waitFor() == 0)
        assertTrue(out.contains("OK: backup runtime selftest passed"))
    }
}
