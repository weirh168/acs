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

    @Test fun cliAndBearerSecretsAreRedacted() {
        val lines = mutableListOf<String>()
        AuditLog.sink = { lines += it }
        try {
            AuditLog.recordAction(
                1, "run_command",
                "--token abc123 --password hunter2",
                "Change", true, "Authorization: Bearer abc.def.ghi",
            )
            AuditLog.recordAction(2, "web_fetch", "https://x.test/?access_token=zzz", "Read", true, "ok")
        } finally {
            AuditLog.sink = null
        }
        assertFalse(lines[0].contains("abc123"))
        assertFalse(lines[0].contains("hunter2"))
        assertFalse(lines[0].contains("abc.def.ghi"))
        assertFalse(lines[1].contains("zzz"))
        assertTrue(lines[1].contains("access_token"))
    }
}
