package com.wangzan101.mika.core.knowledge

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** 自媒体内容雷达脚本的离线自检；有 Python 时实际跑一遍。 */
class SelfMediaRadarScriptTest {
    private val skill = "skills/self-media"
    private val fetch = "scripts/radar_fetch.py"
    private val fuse = "scripts/radar_fuse.py"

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

    private fun run(py: List<String>, script: File, vararg args: String): Pair<Int, String> {
        val p = ProcessBuilder(py + listOf(script.path) + args).redirectErrorStream(true).start()
        val output = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        return p.waitFor() to output
    }

    @Test fun radarScriptsPassOfflineSelfTests() {
        val py = python()
        assumeTrue("no python available", py != null)
        val root = File("src/main/resources/$skill")
        val (fetchCode, fetchOut) = run(py!!, File(root, fetch), "selftest")
        assertTrue(fetchOut, fetchCode == 0)
        assertTrue(fetchOut.contains("OK: radar_fetch selftest passed"))
        val (fuseCode, fuseOut) = run(py, File(root, fuse), "--selftest")
        assertTrue(fuseOut, fuseCode == 0)
        assertTrue(fuseOut.contains("OK: radar_fuse selftest passed"))
    }
}
