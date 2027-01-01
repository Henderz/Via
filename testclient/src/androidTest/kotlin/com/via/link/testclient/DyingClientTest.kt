package com.via.link.testclient

import androidx.test.platform.app.InstrumentationRegistry
import com.via.link.client.ChatMessage
import com.via.link.client.Role
import com.via.link.client.ViaLink
import org.junit.Test

/** run.sh kills this app while it is waiting, and checks that the server notices it. */
class DyingClientTest {
    @Test fun waitToBeKilled() {
        ViaLink(InstrumentationRegistry.getInstrumentation().targetContext).llm.chat(listOf(ChatMessage(Role.USER, "hang death"))) { }
        Thread.sleep(60_000)
    }
}
