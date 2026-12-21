package com.wangzan101.mika.core.knowledge

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Creator Runtime P1 预设登记脚本的离线自检。 */
class CreatorPresetRuntimeTest {
    private val skill = "skills/creator"
    private val script = "scripts/preset_runtime.py"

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

    @Test fun presetRuntimeSelftestPasses() {
        val py = python()
        assumeTrue("no python available", py != null)
        val file = File("src/main/resources/$skill/$script")
        val p = ProcessBuilder(py!! + listOf("-X", "utf8", file.path, "selftest")).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        assertTrue(out, p.waitFor() == 0)
        assertTrue(out.contains("OK: preset runtime selftest passed"))
    }
}
