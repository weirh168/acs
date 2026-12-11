package com.wangzan101.mika.voice

import android.media.AudioAttributes
import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 全双工的通道选择。
 *
 * 这两个判断错一个，AEC 就直接失效（而且是"看不出来"的失效：不报错，只是回声照旧）。
 * 所以钉死：全双工时播放必须走通话用途、采集必须走 VOICE_COMMUNICATION。
 */
class InterpretDuplexTest {

    @Test
    fun fullDuplexPlaysThroughTheCallPath() {
        // 媒体用途在另一条音频路上，AEC 拿不到参考信号 → 必然漏回声
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, InterpretDuplex.usage(true))
    }

    @Test
    fun halfDuplexKeepsMediaPlayback() {
        assertEquals(AudioAttributes.USAGE_MEDIA, InterpretDuplex.usage(false))
    }

    @Test
    fun fullDuplexRecordsFromVoiceCommunication() {
        // MIC 是原始信号，平台 AEC 只对通话声源生效
        assertEquals(MediaRecorder.AudioSource.VOICE_COMMUNICATION, InterpretDuplex.recordSource(true))
    }

    @Test
    fun halfDuplexRecordsFromRawMic() {
        assertEquals(MediaRecorder.AudioSource.MIC, InterpretDuplex.recordSource(false))
    }

    @Test
    fun playbackAndRecordStayOnTheSameSideOfTheSwitch() {
        // 播放走通话、采集走 MIC（或反过来）都不会崩，但 AEC 白挂——这里防止有人只改一半
        assertEquals(
            InterpretDuplex.usage(true) != InterpretDuplex.usage(false),
            InterpretDuplex.recordSource(true) != InterpretDuplex.recordSource(false),
        )
    }
}
