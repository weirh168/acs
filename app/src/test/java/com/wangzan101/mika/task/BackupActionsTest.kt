package com.wangzan101.mika.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BackupActionsTest {
    @Test
    fun parsesPreviewDiff() {
        val p = BackupActions.parsePreview(
            """{"ok":true,"count":3,"cipher":"aes-256-gcm","diff":{"added_in_backup":["plugins/a"],"missing_in_backup":["presets/b"],"changed":["plugins/c"],"unchanged":2}}""",
        )
        assertNotNull(p)
        assertEquals(3, p!!.count)
        assertEquals("aes-256-gcm", p.cipher)
        assertEquals(listOf("plugins/a"), p.added)
        assertEquals(listOf("presets/b"), p.missing)
        assertEquals(listOf("plugins/c"), p.changed)
        assertEquals(2, p.unchanged)
    }

    @Test
    fun rejectsErrorPreview() {
        assertNull(BackupActions.parsePreview("""{"ok":false,"error":"bad"}"""))
        assertNull(BackupActions.parsePreview("not json"))
    }
}
