package com.wangzan101.mika.core.cap.phone

import com.wangzan101.mika.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppProtocolPolicyTest {
    @Test fun mapsPackageSpecificSemanticActions() {
        assertEquals("send", AppProtocolPolicy.actionOf(Verb.ShareText, "com.tencent.mm"))
        assertEquals("search", AppProtocolPolicy.actionOf(Verb.TypeText, "com.ss.android.ugc.aweme"))
        assertEquals("pay", AppProtocolPolicy.actionOf(Verb.Tap, "com.eg.android.AlipayGphone"))
        assertEquals("play", AppProtocolPolicy.actionOf(Verb.Tap, "tv.danmaku.bili"))
        assertEquals("send", AppProtocolPolicy.actionOf(Verb.Tap, "com.xingin.xhs"))
    }

    @Test fun allowlistRejectsUnsupportedAppActions() {
        assertFalse(AppProtocolPolicy.allows("com.xingin.xhs", "send"))
        assertTrue(AppProtocolPolicy.allows("com.tencent.mm", "send"))
        assertTrue(AppProtocolPolicy.allows("com.eg.android.AlipayGphone", "pay"))
        assertFalse(AppProtocolPolicy.allows("tv.danmaku.bili", "pay"))
        assertFalse(AppProtocolPolicy.allows("tv.danmaku.bili", "send"))
    }

    @Test fun sensitiveActionsRequireConfirmation() {
        assertTrue(AppProtocolPolicy.isSensitive("send"))
        assertTrue(AppProtocolPolicy.isSensitive("pay"))
        assertTrue(AppProtocolPolicy.isSensitive("play"))
        assertTrue(AppProtocolPolicy.isSensitive("search"))
        assertFalse(AppProtocolPolicy.isSensitive("read"))
        assertFalse(AppProtocolPolicy.isSensitive("scroll"))
    }
}
