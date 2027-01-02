package com.via.link.ipc

import com.via.link.client.ChatMessage
import com.via.link.client.ChatOptions
import com.via.link.client.ChatResult
import com.via.link.client.Reason
import com.via.link.client.Role
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChatCodecTest {
    private fun refuses(json: String) {
        assertThrows(json, ChatCodec.InvalidException::class.java) { ChatCodec.decodeRequest(json.toByteArray()) }
    }

    @Test fun `request survives the round trip`() {
        val messages = listOf(ChatMessage(Role.SYSTEM, "a\n\"b\" \\ ü 🦓"), ChatMessage(Role.USER, ""), ChatMessage(Role.ASSISTANT, "</think>"))
        val options = ChatOptions(maxTokens = 5, temperature = 0.0, topP = 1.0, replyTimeoutSeconds = 600)
        val decoded = ChatCodec.decodeRequest(ChatCodec.encodeRequest(messages, options))
        assertEquals(messages, decoded.messages)
        assertEquals(options, decoded.options)
        assertEquals(ChatOptions(), ChatCodec.decodeRequest(ChatCodec.encodeRequest(messages, ChatOptions())).options)
    }

    @Test fun `long text is never shortened`() {
        val text = "ü".repeat(600_000)
        assertEquals(text, ChatCodec.decodeRequest(ChatCodec.encodeRequest(listOf(ChatMessage(Role.USER, text)), ChatOptions())).messages[0].text)
        assertEquals(text, ChatCodec.decodeReply(ChatCodec.encodeReply(text, true)).text)
    }

    @Test fun `apps can't pass anything else to the server`() {
        val messages = """"messages":[{"role":"user","text":"x"}]"""
        for (extra in listOf("url", "path", "headers", "model", "stream", "max_tokens")) refuses("""{$messages,"$extra":"x"}""")
        refuses("""{"messages":[{"role":"user","text":"x","name":"y"}]}""")
        refuses("""{"messages":[{"role":"tool","text":"x"}]}""")
        refuses("""{"messages":[{"role":"user","text":5}]}""")
        refuses("""{"messages":[]}""")
        refuses("""{$messages,"maxTokens":"5"}""")
        refuses("""{$messages,"maxTokens":5.5}""")
        refuses("""{$messages,"replyTimeoutSeconds":1.5}""")
        refuses("")
        refuses("""{"messages":[{"role":"user","text":"x"}""") // cut off
    }

    @Test fun `extra parameters are passed on, but not the reserved ones`() {
        val extra = """{"reasoning_effort":"low","top_k":20,"chat_template_kwargs":{"enable_thinking":true},"stop":["a","\u00fc"],"x":null}"""
        val messages = listOf(ChatMessage(Role.USER, "x"))
        val decoded = ChatCodec.decodeRequest(ChatCodec.encodeRequest(messages, ChatOptions(extraJson = extra))).options.extraJson!!
        assertEquals(JSONObject(extra).toString(), JSONObject(decoded).toString())
        for (bad in listOf("""{"model":"x"}""", """{"messages":[]}""", """{"stream":true}""", "[]", "", "x", "{")) {
            assertThrows(bad, ChatCodec.InvalidException::class.java) { ChatCodec.encodeRequest(messages, ChatOptions(extraJson = bad)) }
        }
        // Via Link checks it again, in case an app doesn't use the library
        for (bad in listOf("""{"model":"x"}""", """{"stream":true}""", "[]", "5")) refuses("""{"messages":[{"role":"user","text":"x"}],"extra":$bad}""")
    }

    @Test fun `options out of range are refused`() {
        for (options in listOf(ChatOptions(maxTokens = 0), ChatOptions(maxTokens = 32769), ChatOptions(temperature = -0.1),
            ChatOptions(temperature = 2.1), ChatOptions(temperature = Double.NaN), ChatOptions(topP = 0.0), ChatOptions(topP = 1.1),
            ChatOptions(replyTimeoutSeconds = 0), ChatOptions(replyTimeoutSeconds = 601))) {
            assertThrows(ChatCodec.InvalidException::class.java) { ChatCodec.encodeRequest(listOf(ChatMessage(Role.USER, "x")), options) }
        }
    }

    @Test fun `text doesn't show up in toString or errors`() {
        assertFalse("secret" in ChatMessage(Role.USER, "secret").toString())
        assertFalse("secret" in ChatResult.Reply("secret", false).toString())
        assertFalse("secret" in ChatOptions(extraJson = """{"a":"secret"}""").toString())
        val error = assertThrows(ChatCodec.InvalidException::class.java) { ChatCodec.decodeRequest("secret {".toByteArray()) }
        assertFalse("secret" in error.stackTraceToString())
    }

    @Test fun `reason codes are part of the interface`() {
        assertEquals(Reason.entries.size, Reason.entries.map { it.code }.distinct().size)
        assertEquals(8, Reason.MODEL_LOADING.code)
        assertEquals(9, Reason.CONVERSATION_TOO_LONG.code)
        assertEquals(14, Reason.NO_ANSWER.code)
    }
}
