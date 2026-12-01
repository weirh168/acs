package com.wangzan101.mika.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RateErrorsTest {
    @Test fun quota() {
        assertEquals(RateErrors.Kind.QUOTA, RateErrors.classify("errcode 45009 api freq out of limit"))
        assertEquals(RateErrors.Kind.QUOTA, RateErrors.classify("今日配额已用完"))
    }

    @Test fun freq() {
        assertEquals(RateErrors.Kind.FREQ, RateErrors.classify("45011 too many requests"))
        assertEquals(RateErrors.Kind.FREQ, RateErrors.classify("操作频繁,请稍后再试"))
    }

    @Test fun param() {
        assertEquals(RateErrors.Kind.PARAM, RateErrors.classify("invalid parameter: amount"))
    }

    @Test fun normalErrorIsNotRateError() {
        assertNull(RateErrors.classify("app_not_found"))
    }

    @Test fun backoffGrowsAndCaps() {
        assertEquals(1_000L, RateErrors.backoffMs(0))
        assertEquals(2_000L, RateErrors.backoffMs(1))
        assertEquals(4_000L, RateErrors.backoffMs(2))
        assertEquals(8_000L, RateErrors.backoffMs(3))
        assertEquals(8_000L, RateErrors.backoffMs(9))
    }
}
