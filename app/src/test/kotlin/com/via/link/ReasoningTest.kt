package com.via.link

import org.junit.Assert.assertEquals
import org.junit.Test

class ReasoningTest {
    @Test fun `removes reasoning`() {
        assertEquals("Hi", Reasoning.remove("<think>a\nb</think>\n\nHi"))
        assertEquals("Hi", Reasoning.remove("\n<think>\n</think>Hi"))
        assertEquals("Hi", Reasoning.remove("opening tag was in the template</think>Hi"))
        assertEquals("Hi", Reasoning.remove("[THINK]a[/THINK]Hi"))
        assertEquals("", Reasoning.remove("<think>never finished"))
    }

    @Test fun `leaves normal text alone`() {
        for (text in listOf("Hi", " Hi \n", "", "The tags <think> and </think> mark reasoning", "a <think> b")) {
            assertEquals(text, Reasoning.remove(text))
        }
    }
}
