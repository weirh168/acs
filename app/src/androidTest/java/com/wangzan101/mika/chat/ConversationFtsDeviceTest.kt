package com.wangzan101.mika.chat

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationFtsDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "fts-device-test"
    private val index = ConversationFtsIndex(context)

    @After fun tearDown() = index.remove(id)

    @Test fun indexesAndSearchesChineseEpisode() {
        index.remove(id)
        index.index(
            id, "数据库部署", 1L,
            listOf(ConversationSearch.IndexedSegment("上次数据库部署的步骤和回滚方法", "turn:0")),
        )
        assertTrue(index.searchIds("数据库部署", 10)?.contains(id) == true)
        assertTrue(index.needsIndex(id, 2L))
    }
}
