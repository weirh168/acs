package com.wangzan101.mika.core.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.roundToInt

/** 1.71:接地模型各种坐标写法的解析(1.56 修过的几种格式)。断言只看「认不认得这种写法」,缩放用同一公式算。 */
class GroundingBoxTest {
    /** 0–1000 的框换算到 0–999(与实现同一公式)。 */
    private fun s(vararg v: Int) = v.map { (it * 999.0 / 1000).roundToInt() }.toIntArray()

    private fun p(text: String) = GroundingBox.parse(text)?.toList()

    @Test fun bareFourNumbersScaleTo999() {
        assertArrayEquals(s(100, 200, 300, 400), GroundingBox.parse("[100, 200, 300, 400]"))
    }

    @Test fun bbox2dJsonIsAccepted() {
        assertArrayEquals(s(100, 200, 300, 400), GroundingBox.parse("{\"bbox_2d\": [100, 200, 300, 400]}"))
    }

    @Test fun parenthesisedBoxIsAccepted() {
        assertArrayEquals(s(100, 200, 300, 400), GroundingBox.parse("(100, 200, 300, 400)"))
    }

    @Test fun plainFourNumbersAreAccepted() {
        assertArrayEquals(s(100, 200, 300, 400), GroundingBox.parse("大概是 100, 200, 300, 400 这一块"))
    }

    @Test fun uitarsBoxTokensAreStripped() {
        assertArrayEquals(s(500, 600, 700, 800), GroundingBox.parse("<|box_start|>(500, 600, 700, 800)<|box_end|>"))
    }

    @Test fun ratioBoxIsScaledFromThousandths() {
        assertArrayEquals(s(500, 400, 900, 800), GroundingBox.parse("[0.5, 0.4, 0.9, 0.8]"))
    }

    @Test fun reversedOrOutOfRangeBoxIsRejected() {
        assertNull(p("[300, 200, 100, 400]"))
        assertNull(p("[0, 0, 1200, 400]"))
    }

    @Test fun nullishReplyIsRejected() {
        assertNull(p("null"))
        assertNull(p("看不出"))
    }
}
