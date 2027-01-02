package com.via.link.testclient

import androidx.test.platform.app.InstrumentationRegistry
import com.via.link.client.ChatMessage
import com.via.link.client.ChatResult
import com.via.link.client.LlmStatus
import com.via.link.client.Reason
import com.via.link.client.Role
import com.via.link.client.ViaLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** run.sh stops Via Link while this app is waiting for a reply. */
class DyingViaLinkTest {
    @Test fun callFailsAndNextOneWorks() {
        ViaLink(InstrumentationRegistry.getInstrumentation().targetContext).use { via ->
            val results = LinkedBlockingQueue<ChatResult>()
            via.llm.chat(listOf(ChatMessage(Role.USER, "hang via link stops"))) { results.add(it) }
            // well before the time limit of 120 s
            assertEquals(ChatResult.Failed(Reason.DISCONNECTED), results.poll(30, TimeUnit.SECONDS))
            assertNull("second result", results.poll(1, TimeUnit.SECONDS))

            val status = LinkedBlockingQueue<LlmStatus>()
            via.llm.status { status.add(it) }
            assertEquals(LlmStatus.Ready, status.poll(30, TimeUnit.SECONDS))
        }
    }
}
