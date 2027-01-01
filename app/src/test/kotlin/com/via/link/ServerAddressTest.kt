package com.via.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerAddressTest {
    @Test fun `works with and without v1`() {
        for (input in listOf("https://llm.example.com", "https://llm.example.com/", "https://llm.example.com/v1",
            " https://llm.example.com/v1/ ", "llm.example.com", "HTTPS://llm.example.com/v1")) {
            val address = ServerAddress.parse(input)!!
            assertEquals(input, "https://llm.example.com/health", address.health.toString())
            assertEquals(input, "https://llm.example.com/v1/chat/completions", address.chat.toString())
        }
    }

    @Test fun `keeps port and base path`() {
        assertEquals("https://llm.example.com:8443/llm/health", ServerAddress.parse("https://llm.example.com:8443/llm/v1")!!.health.toString())
        assertEquals("https://[::1]:8443/health", ServerAddress.parse("https://[::1]:8443")!!.health.toString())
        assertEquals("https://llm.example.com/notv1/health", ServerAddress.parse("https://llm.example.com/notv1")!!.health.toString())
    }

    @Test fun `refuses everything but plain HTTPS addresses`() {
        for (input in listOf("", " ", "http://llm.example.com", "ftp://llm.example.com", "https://", "https:///v1",
            "https://user:password@llm.example.com", "https://llm.example.com?x=1", "https://llm.example.com#x",
            "https://llm.example.com:99999", "https://llm example.com")) {
            assertNull(input, ServerAddress.parse(input))
        }
    }
}
