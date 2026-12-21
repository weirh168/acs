package com.wangzan101.mika.core.knowledge

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 随包脚本的冒烟检查:每个脚本都要在包内可读、带 SPDX 头与 Usage 说明。
 * 真正执行脚本需要沙箱环境,这里守的是"文件与清单一致、能被 run_bundled_script 找到"。
 */
class BundledScriptsSmokeTest {
    private val scripts = listOf(
        "skills/construction-scheme" to "scripts/scheme.py",
        "skills/documents" to "scripts/extract_pdf.py",
        "skills/fuyuntang-bazi" to "scripts/bazi.py",
        "skills/fuyuntang-bazi" to "scripts/engine.py",
        "skills/fuyuntang-bazi" to "scripts/fuyuntang.py",
        "skills/fuyuntang-bazi" to "scripts/fy_core.py",
        "skills/fuyuntang-bazi" to "scripts/predict_record.py",
        "skills/fuyuntang-bazi" to "scripts/structcheck.py",
        "skills/laohuangli" to "scripts/huangli.py",
        "skills/mark-six-m23" to "scripts/m23.py",
        "skills/mark-six-m23" to "scripts/m23data.py",
        "skills/mark-six-m23" to "scripts/m23report.py",
        "skills/mark-six-m23" to "scripts/fetch_2130.py",
        "skills/mark-six-m23" to "scripts/m23verify.py",
        "skills/mark-six-m23" to "scripts/m23zodiac.py",
        "skills/mark-six-m23" to "scripts/selftest.py",
        "skills/mark-six-zodiac" to "scripts/zodiac.py",
        "skills/office-docx" to "scripts/docx.py",
        "skills/office-pptx" to "scripts/pptx.py",
        "skills/office-xlsx" to "scripts/xlsx.py",
        "skills/qihao-assistant" to "scripts/qihao.py",
        "skills/sanliao-fengshui" to "scripts/sanliao.py",
    )

    @Test fun everyListedScriptIsShippedAndDocumented() {
        for ((skill, script) in scripts) {
            val path = skill + "/" + script
            val text = javaClass.classLoader.getResourceAsStream(path)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            assertTrue("$path is missing from the bundle", text != null)
            assertTrue("$path needs SPDX-License-Identifier: Apache-2.0", "SPDX-License-Identifier: Apache-2.0" in text!!)
            assertTrue("$path needs a Usage: line", "Usage:" in text)
        }
    }

    /** 沙箱同步必须带上技能自带的 data/ 与 vendor/:脚本运行时按相对路径读它们。 */
    @Test fun sandboxSyncCarriesSkillDataAndVendor() {
        val files = GuideCatalog.loadBundled().sandboxFiles()
        assertTrue("cities.json", "skills/fuyuntang-bazi/data/cities.json" in files)
        assertTrue("vendor", files.keys.any { it.startsWith("skills/fuyuntang-bazi/vendor/lunar_python/") })
        assertTrue("manifest", "skills/fuyuntang-bazi/scripts/manifest.json" in files)
    }
}
