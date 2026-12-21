package com.wangzan101.mika.core.tool

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** 模型常把数组参数写成字符串；Args 要能还原，同时继续拒绝真正非法的参数。 */
class ArgsListTest {
    private val tool = ToolDef("t", "d", mapOf("args" to strArray("d", 8)), listOf("args"))
    private fun read(v: JsonElement) = Args(tool, JsonObject(mapOf("args" to v))).strList("args", 1, 8)

    @Test fun stringifiedJsonArrayIsRecovered() {
        assertEquals(listOf("write", "spec.json", "out.docx"), read(JsonPrimitive("""["write", "spec.json", "out.docx"]""")))
    }

    @Test fun pythonStyleArrayIsRecovered() {
        assertEquals(listOf("write", "a/b.txt", "c d.docx"), read(JsonPrimitive("['write', 'a/b.txt', 'c d.docx']")))
        assertEquals(listOf("read", "x.txt"), read(JsonPrimitive("[read, x.txt]")))
    }

    @Test fun singleStringAndRealArrayAreAccepted() {
        assertEquals(listOf("help"), read(JsonPrimitive("help")))
        assertEquals(listOf("a", "b"), read(kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b")))))
    }

    @Test fun brokenListIsStillRejected() {
        assertThrows(ArgError::class.java) { read(JsonPrimitive("['unterminated]")) }
        assertThrows(ArgError::class.java) { read(JsonPrimitive("[]")) }
    }
}
