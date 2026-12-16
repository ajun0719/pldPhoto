package com.ajun.pldphoto

import com.ajun.pldphoto.core.AiAdvisor
import com.ajun.pldphoto.core.ParamKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * AI 诊断里唯一容易出错的是"模型返回的 JSON 能不能稳定解析"。
 * 网络调用没法在单测里跑，但解析这一层可以，而且它是最该有测试的地方。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AiAdvisorTest {

    @Test
    fun parses_plain_json() {
        val a = AiAdvisor.parse(
            """{"stock":"mini13","deltas":{"TEMPERATURE":-8,"CONTRAST":12},"why":"偏冷发闷","next":"再打一张"}"""
        )
        assertEquals("mini13", a.stockId)
        assertEquals(2, a.deltas.size)
        assertEquals(-8f, a.deltas[ParamKey.TEMPERATURE]!!, 0.01f)
        assertEquals(12f, a.deltas[ParamKey.CONTRAST]!!, 0.01f)
        assertEquals("偏冷发闷", a.reason)
        assertEquals("再打一张", a.next)
    }

    @Test
    fun parses_fenced_json_and_ignores_unknown_or_tiny_values() {
        val a = AiAdvisor.parse(
            """
            ```json
            {"stock":null,"deltas":{"SATURATION":-14,"NOT_A_PARAM":20,"EXPOSURE":0.2},"why":"太艳"}
            ```
            """.trimIndent()
        )
        assertNull("stock 为 null 时不应换机型", a.stockId)
        assertEquals(1, a.deltas.size)
        assertEquals(-14f, a.deltas[ParamKey.SATURATION]!!, 0.01f)
        assertTrue("小于 0.5 的调整应当忽略", !a.deltas.containsKey(ParamKey.EXPOSURE))
    }

    @Test
    fun stock_string_null_is_treated_as_no_change() {
        val a = AiAdvisor.parse("""{"stock":"null","deltas":{},"why":"已经合适","next":""}""")
        assertNull(a.stockId)
        assertTrue(a.noChange)
    }

    /** 模型返回散文时应当给出可读错误，而不是把乱码当成空建议 */
    @Test
    fun malformed_content_raises_readable_error() {
        val e = runCatching { AiAdvisor.parse("模型今天心情不好，什么都不想说") }.exceptionOrNull()
        assertTrue("应抛出 IOException", e is java.io.IOException)
        assertTrue("错误信息应可读", e?.message?.contains("JSON") == true)
    }
}
