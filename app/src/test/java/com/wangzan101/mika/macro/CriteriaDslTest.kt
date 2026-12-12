package com.wangzan101.mika.macro

import com.wangzan101.mika.core.macro.Criteria
import com.wangzan101.mika.core.macro.CriteriaDsl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 判据的文本写法。
 *
 * 这个解析器决定"存下来的那句话"能不能变成真判据，所以两头都要钉住：
 * 能解析的要准，写错的要**安静地变成 null**（不能变成永远成功，也不能永远失败）。
 */
class CriteriaDslTest {

    @Test
    fun alarmParsesHourAndMinute() {
        assertEquals(Criteria.Alarm(7, 30), CriteriaDsl.parse("alarm:07:30"))
        // 单位数也认
        assertEquals(Criteria.Alarm(9, 5), CriteriaDsl.parse("alarm:9:5"))
    }

    @Test
    fun fileDefaultIsOneByte() {
        assertEquals(Criteria.FileExists("/sdcard/a.md", 1), CriteriaDsl.parse("file:/sdcard/a.md"))
    }

    @Test
    fun fileWithMinBytes() {
        assertEquals(
            Criteria.FileExists("/sdcard/Download/a.md", 100),
            CriteriaDsl.parse("file:/sdcard/Download/a.md:100"),
        )
    }

    @Test
    fun screenLabelKeepsChineseAndSpaces() {
        assertEquals(Criteria.ScreenNode("发布成功"), CriteriaDsl.parse("screen:发布成功"))
        assertEquals(Criteria.ScreenNode("发 送"), CriteriaDsl.parse("screen:发 送"))
    }

    @Test
    fun messageSplitsTargetAndText() {
        assertEquals(
            Criteria.Message("文件传输助手", "自检 1234"),
            CriteriaDsl.parse("msg:文件传输助手:自检 1234"),
        )
    }

    @Test
    fun fileHashParsesPathAndPrefix() {
        assertEquals(
            Criteria.FileHash("/sdcard/a.md", "9f86d081884c7d65"),
            CriteriaDsl.parse("filehash:/sdcard/a.md:9f86d081884c7d65"),
        )
    }

    @Test
    fun fileHashRejectsNonHexOrTooShort() {
        assertNull(CriteriaDsl.parse("filehash:/sdcard/a.md:xyzxyzxyzxyz"))
        assertNull(CriteriaDsl.parse("filehash:/sdcard/a.md:9f86"))
        assertNull(CriteriaDsl.parse("filehash:/sdcard/a.md"))
    }

    @Test
    fun fileHashForBuildsUsableCriteria() {
        val text = CriteriaDsl.fileHashFor("/sdcard/Download/a.md", "18b78a9e4975687851c3bce0bc77470f")
        assertEquals("filehash:/sdcard/Download/a.md:18b78a9e49756878", text)
        // 生成出来的必须能被自己解析回去
        assertEquals(
            Criteria.FileHash("/sdcard/Download/a.md", "18b78a9e49756878"),
            CriteriaDsl.parse(text),
        )
    }

    @Test
    fun fileHashForRejectsBadInput() {
        assertNull(CriteriaDsl.fileHashFor("", "18b78a9e49756878"))
        assertNull(CriteriaDsl.fileHashFor("/sdcard/a.md", "xyz"))
        assertNull(CriteriaDsl.fileHashFor("/sdcard/a.md", "18b78a9e"))
    }

    @Test
    fun brokenInputIsNullNotSomethingTruthy() {
        // 写坏了就是"没声明判据"，绝不猜
        assertNull(CriteriaDsl.parse(null))
        assertNull(CriteriaDsl.parse(""))
        assertNull(CriteriaDsl.parse("   "))
        assertNull(CriteriaDsl.parse("alarm:25:99"))
        assertNull(CriteriaDsl.parse("alarm:abc"))
        assertNull(CriteriaDsl.parse("file:"))
        assertNull(CriteriaDsl.parse("screen:"))
        assertNull(CriteriaDsl.parse("msg:只有目标"))
        assertNull(CriteriaDsl.parse("unknown:whatever"))
    }

    @Test
    fun formatRoundTrips() {
        listOf(
            "alarm:07:30",
            "file:/sdcard/a.md",
            "file:/sdcard/a.md:100",
            "screen:发布成功",
            "msg:文件传输助手:自检 1234",
            "filehash:/sdcard/a.md:9f86d081884c7d65",
        ).forEach { text ->
            assertEquals(text, CriteriaDsl.format(CriteriaDsl.parse(text)))
        }
    }
}
