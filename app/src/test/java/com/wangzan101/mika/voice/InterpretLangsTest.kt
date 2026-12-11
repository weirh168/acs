package com.wangzan101.mika.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语言表：这些数字是探测脚本实测出来的（tools/probe_live_translate_langs.py），
 * 改动它要同时在真机上重跑一遍，不能凭印象加。
 */
class InterpretLangsTest {

    @Test
    fun voicedCountMatchesProbe() {
        // 实测：29 种能出译文语音
        assertEquals(29, InterpretLangs.ALL.count { it.voiced })
    }

    @Test
    fun textOnlyCountMatchesProbe() {
        // 实测：31 种只有文本，开了播报也是静音
        assertEquals(31, InterpretLangs.ALL.count { !it.voiced })
    }

    @Test
    fun everyVoicedLanguageIsRecognisedByTheServer() {
        // 可出声那 29 个就是官方「语音+文本」清单，少一个都不行
        val mustHave = listOf(
            "zh", "en", "de", "it", "pt", "es", "ja", "ko", "fr", "ru", "th", "id",
            "ar", "vi", "tr", "fi", "pl", "hi", "nl", "cs", "ur", "fil", "sv", "da",
            "he", "is", "ms", "nb", "fa",
        )
        mustHave.forEach { code ->
            val lang = InterpretLangs.of(code)
            assertNotNull("$code 应该在语言表里", lang)
            assertTrue("$code 应该能出译文语音", lang!!.voiced)
        }
        assertEquals(mustHave.size, InterpretLangs.ALL.count { it.voiced })
    }

    @Test
    fun cantoneseIsTextOnly() {
        // 实测报错原文：Target language 'yue' only supports text output
        val yue = InterpretLangs.of("yue")
        assertNotNull(yue)
        assertFalse("粤语只有文字，没有译文语音", yue!!.voiced)
    }

    @Test
    fun unknownAndRejectedCodesAreAbsent() {
        // 这些是实测被服务端明确拒绝的（含带地域的写法），不能混进来
        listOf("zh-CN", "zh-TW", "pt-BR", "tl", "jw", "xx").forEach {
            assertNull("$it 不该在语言表里", InterpretLangs.of(it))
        }
    }

    @Test
    fun codeLookupIsCaseInsensitiveAndTrimmed() {
        assertEquals("en", InterpretLangs.of("  EN ")?.code)
    }

    @Test
    fun voicedFallsBackToTrueForUnknown() {
        // 表里没有的语言不能因为"查不到"就被当成哑巴
        assertTrue(InterpretLangs.voiced("xx"))
        assertFalse(InterpretLangs.voiced("yue"))
    }

    @Test
    fun commonLanguagesComeFirstInDisplayOrder() {
        val ordered = InterpretLangs.ordered()
        assertEquals(InterpretLangs.COMMON, ordered.take(InterpretLangs.COMMON.size).map { it.code })
        // 其余按英文名排序，方便在抽屉里扫
        val rest = ordered.drop(InterpretLangs.COMMON.size).map { it.english.lowercase() }
        assertEquals(rest.sorted(), rest)
    }

    @Test
    fun searchHitsCodeEnglishChineseAndNative() {
        fun codes(q: String) = InterpretLangs.search(q).map { it.code }
        assertTrue("vi" in codes("vi"))
        assertTrue("en" in codes("english"))
        assertTrue("ja" in codes("日本"))
        assertTrue("ko" in codes("한국"))
        // 搜不到时给空表，而不是把整张表倒出来
        assertTrue(codes("zzzz").isEmpty())
    }

    @Test
    fun emptySearchReturnsEverything() {
        assertEquals(InterpretLangs.ALL.size, InterpretLangs.search("  ").size)
    }

    @Test
    fun labelDropsChineseNameWhenUiIsNotChinese() {
        val en = InterpretLangs.of("en")!!
        assertEquals("English", InterpretLangs.label(en, withChinese = false))
        assertEquals("English · 英语", InterpretLangs.label(en, withChinese = true))
        // 两边写法一样时不要重复（中文 / 中文）
        val zh = InterpretLangs.of("zh")!!
        assertEquals("中文", InterpretLangs.label(zh, withChinese = true))
    }
}
