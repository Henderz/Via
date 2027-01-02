package com.via.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class StorageTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test fun `usage has the newest 200 entries`() {
        val log = UsageLog(context)
        assertTrue(log.entries().isEmpty())
        for (i in 1..205) log.add("llm", "app$i", i.toLong())
        assertEquals((205 downTo 6).map { "$it llm app$it" }, log.entries().map { "${it.time} ${it.service} ${it.packageName}" })
        log.clear()
        assertTrue(log.entries().isEmpty())
    }

    @Test fun `nothing is set up at first`() {
        assertNull(Settings(context).llm())
        assertEquals("", Settings(context).address)
    }

    @Test fun `settings are kept`() {
        Settings(context).save(" https://llm.example.com/v1 ", " your-model-name ", mapOf(Timeout.REPLY to 600))
        val config = Settings(context).llm()
        assertNotNull(config)
        assertEquals("your-model-name", config!!.model)
        assertEquals(600_000, config.replyTimeoutMs)
        assertEquals(3_000, config.statusTimeoutMs)
    }

    @Test fun `thinking is off until it is changed`() {
        val settings = Settings(context)
        assertEquals(Thinking.OFF, settings.thinking)
        settings.save("https://llm.example.com", "your-model-name", emptyMap(), Thinking.SERVER)
        assertEquals(Thinking.SERVER, Settings(context).llm()!!.thinking)
    }

    @Test fun `value that can't be chosen anymore becomes the recommended one`() {
        Settings(context).save("https://llm.example.com", "your-model-name", mapOf(Timeout.STATUS to 10))
        assertEquals(3, Settings(context).seconds(Timeout.STATUS))
    }

    @Test fun `recommended time limits`() {
        assertEquals(listOf(3, 5, 120), Timeout.entries.map { it.recommended })
        assertEquals(600, Timeout.REPLY.choices.max())
        assertTrue(Timeout.entries.all { it.recommended in it.choices })
    }
}
