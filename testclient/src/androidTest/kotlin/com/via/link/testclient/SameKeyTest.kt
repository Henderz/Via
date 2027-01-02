package com.via.link.testclient

import android.Manifest
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import com.via.link.client.Availability
import com.via.link.client.ChatMessage
import com.via.link.client.ChatOptions
import com.via.link.client.ChatResult
import com.via.link.client.LlmStatus
import com.via.link.client.Reason
import com.via.link.client.Role
import com.via.link.client.ViaLink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The fake server answers depending on the message, see emulator-tests/fake_llama.py. */
class SameKeyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val via = ViaLink(context)

    @After fun close() = via.close()

    private fun chat(vararg messages: ChatMessage, options: ChatOptions = ChatOptions()): ChatResult {
        val results = LinkedBlockingQueue<ChatResult>()
        via.llm.chat(messages.toList(), options) { results.add(it) }
        return results.poll(60, TimeUnit.SECONDS)!!.also { assertNull("second result", results.poll(200, TimeUnit.MILLISECONDS)) }
    }

    private fun chat(text: String) = chat(ChatMessage(Role.USER, text))

    @Test fun hasNoInternetPermission() {
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
        assertEquals(Availability.READY_TO_CONNECT, via.availability())
    }

    @Test fun status() {
        val results = LinkedBlockingQueue<LlmStatus>()
        via.llm.status { results.add(it) }
        assertEquals(LlmStatus.Ready, results.poll(30, TimeUnit.SECONDS))
    }

    @Test fun sampleChat() {
        val options = ChatOptions(maxTokens = 50, temperature = 0.2, topP = 0.9)
        assertEquals(ChatResult.Reply("echo: ZEBRA-TEXT ü 🦓", false),
            chat(ChatMessage(Role.SYSTEM, "x"), ChatMessage(Role.USER, "ZEBRA-TEXT ü 🦓"), options = options))
    }

    @Test fun textOverTheAndroidLimit() {
        val request = "z".repeat(1_500_000)
        assertEquals(ChatResult.Reply("length: 1500000", false), chat(request))
        assertEquals(ChatResult.Reply("z".repeat(3_000_000), false), chat("big"))
        assertEquals(ChatResult.Failed(Reason.TOO_LARGE), chat("z".repeat(2_100_000)))
        assertEquals(ChatResult.Failed(Reason.TOO_LARGE), chat("too big"))
    }

    @Test fun reasons() {
        assertEquals(ChatResult.Failed(Reason.CONVERSATION_TOO_LONG), chat("context"))
        assertEquals(ChatResult.Failed(Reason.MODEL_LOADING), chat("loading"))
        assertEquals(ChatResult.Failed(Reason.REDIRECTED), chat("redirect"))
        assertEquals(ChatResult.Failed(Reason.NO_ANSWER), chat("only thinking"))
        assertEquals(ChatResult.Reply("answer", false), chat("thinking"))
        assertEquals(ChatResult.Failed(Reason.INVALID_REQUEST), chat(ChatMessage(Role.USER, "x"), options = ChatOptions(maxTokens = 0)))
    }

    @Test fun severalCallsAtOnce() {
        val results = LinkedBlockingQueue<ChatResult>()
        repeat(2) { via.llm.chat(listOf(ChatMessage(Role.USER, "slow"))) { results.add(it) } }
        repeat(2) { assertEquals(ChatResult.Reply("slow", false), results.poll(30, TimeUnit.SECONDS)) }
        val hanging = (1..2).map { via.llm.chat(listOf(ChatMessage(Role.USER, "hang"))) { } }
        Thread.sleep(1000)
        assertEquals(ChatResult.Failed(Reason.BUSY), chat("x"))
        hanging.forEach { it.cancel() }
        Thread.sleep(1000)
        assertTrue(chat("x") is ChatResult.Reply) // cancelling made room again
    }

    @Test fun extraParameters() {
        val extra = """{"reasoning_effort":"low","top_k":20}"""
        assertEquals(ChatResult.Reply(extra, false), chat(ChatMessage(Role.USER, "extra"), options = ChatOptions(extraJson = extra)))
        assertEquals(ChatResult.Failed(Reason.INVALID_REQUEST),
            chat(ChatMessage(Role.USER, "extra"), options = ChatOptions(extraJson = """{"model":"other"}""")))
    }

    @Test fun ownTimeLimit() {
        val start = System.nanoTime()
        assertEquals(ChatResult.Failed(Reason.TIMEOUT), chat(ChatMessage(Role.USER, "hang timeout"), options = ChatOptions(replyTimeoutSeconds = 2)))
        assertTrue((System.nanoTime() - start) / 1e9 < 10)
    }

    /** run.sh checks that the server noticed it. */
    @Test fun cancel() {
        val results = LinkedBlockingQueue<ChatResult>()
        val call = via.llm.chat(listOf(ChatMessage(Role.USER, "hang cancel"))) { results.add(it) }
        Thread.sleep(2000)
        call.cancel()
        call.cancel()
        assertEquals(ChatResult.Cancelled, results.poll(1, TimeUnit.SECONDS))
        assertNull(results.poll(2, TimeUnit.SECONDS))
    }
}
