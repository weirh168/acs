package com.wangzan101.mika.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Test

class ReminderSpeechTest {
    @Test
    fun `去掉元描述前缀`() {
        assertEquals("吃药了", ReminderSpeech.normalize("用语音朗读通知主人吃药了"))
        assertEquals("吃药了", ReminderSpeech.normalize("语音朗读，通知主人：吃药了！"))
        assertEquals("给妈妈打电话了", ReminderSpeech.normalize("提醒我给妈妈打电话了"))
    }

    @Test
    fun `正常句子不动`() {
        assertEquals("主人，该吃药了", ReminderSpeech.normalize("主人，该吃药了"))
        assertEquals("喝水", ReminderSpeech.normalize("喝水"))
    }

    @Test
    fun `剥完为空时保留原文`() {
        assertEquals("朗读", ReminderSpeech.normalize("朗读"))
    }
}
