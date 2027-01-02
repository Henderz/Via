package com.via.link.testclient

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.platform.app.InstrumentationRegistry
import com.via.link.client.Availability
import com.via.link.client.ChatMessage
import com.via.link.client.ChatResult
import com.via.link.client.Reason
import com.via.link.client.Role
import com.via.link.client.ViaLink
import com.via.link.ipc.IViaLink
import com.via.link.ipc.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** run.sh signs this app with another key than Via Link for these tests. */
class DifferentKeyTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun libraryRefusesToSend() {
        val via = ViaLink(context)
        assertEquals(Availability.WRONG_SIGNATURE, via.availability())
        val results = LinkedBlockingQueue<ChatResult>()
        via.llm.chat(listOf(ChatMessage(Role.USER, "different key"))) { results.add(it) }
        assertEquals(ChatResult.Failed(Reason.WRONG_SIGNATURE), results.poll(10, TimeUnit.SECONDS))
    }

    /** An app that doesn't use the library, or a changed one. */
    @Test fun viaLinkRefusesEveryCall() {
        val binders = LinkedBlockingQueue<IBinder>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) { binders.add(binder) }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent().setComponent(ComponentName(Protocol.PACKAGE, Protocol.SERVICE_CLASS))
        assertTrue(context.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try {
            val via = IViaLink.Stub.asInterface(binders.poll(20, TimeUnit.SECONDS)!!)
            assertThrows(SecurityException::class.java) { via.version }
            assertThrows(SecurityException::class.java) { via.getService("llm", 1) }
        } finally {
            context.unbindService(connection)
        }
    }
}
