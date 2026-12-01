package com.wangzan101.mika.core.action

import org.junit.Assert.assertTrue
import org.junit.Test

class AuditStrictTest {
    @Test fun strictFlagIsWritten() {
        val lines = mutableListOf<String>()
        AuditLog.sink = { lines += it }
        try {
            AuditLog.recordAction(1, "phone_tap", "{\"ref\":\"@e1\"}", "External", true, "ok", strict = true)
            AuditLog.recordAction(2, "phone_tap", "{\"ref\":\"@e2\"}", "External", true, "ok", strict = false)
        } finally {
            AuditLog.sink = null
        }
        assertTrue(lines[0].contains("strict=1"))
        assertTrue(lines[1].contains("strict=0"))
    }
}
