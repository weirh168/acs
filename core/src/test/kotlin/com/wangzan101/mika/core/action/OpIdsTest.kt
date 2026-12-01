package com.wangzan101.mika.core.action

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class OpIdsTest {
    @Test fun whitespaceAndCaseDoNotMatter() {
        assertEquals(
            OpIds.of("phone_send", "{\"to\":\"A\",\"text\":\"hi\"}"),
            OpIds.of("phone_send", "{ \"to\" : \"A\" , \"text\" : \"HI\" }"),
        )
    }

    @Test fun differentArgsGiveDifferentIds() {
        assertNotEquals(
            OpIds.of("phone_send", "{\"to\":\"A\"}"),
            OpIds.of("phone_send", "{\"to\":\"B\"}"),
        )
        assertNotEquals(
            OpIds.of("phone_send", "{\"to\":\"A\"}"),
            OpIds.of("phone_share", "{\"to\":\"A\"}"),
        )
    }
}
