package com.wangzan101.mika.core.action

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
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

    @Test fun sensitiveArgumentsAreRedacted() {
        val lines = mutableListOf<String>()
        AuditLog.sink = { lines += it }
        try {
            AuditLog.recordAction(
                1, "run_bundled_script",
                "{\"password\":\"hunter2\",\"token\":\"abc123\",\"text\":\"hello\"}",
                "Change", true, "{\"password\":\"hunter2\",\"ok\":true}",
            )
        } finally {
            AuditLog.sink = null
        }
        assertFalse(lines[0].contains("hunter2"))
        assertFalse(lines[0].contains("abc123"))
        assertTrue(lines[0].contains("text"))
        assertTrue(lines[0].contains("hello"))
    }
}
