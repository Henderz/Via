package com.via.link

import com.sun.net.httpserver.HttpServer
import com.via.link.client.Reason
import okhttp3.Dns
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Two servers on the same port of two addresses, so that only DNS decides which one answers. */
@RunWith(RobolectricTestRunner::class)
class NetworkTest {
    private val first = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val second = HttpServer.create(InetSocketAddress("127.0.0.2", first.address.port), 0)
    private val hosts = CopyOnWriteArrayList<String>()
    private val clientPorts = CopyOnWriteArrayList<Int>()
    private val arrived = CountDownLatch(1)
    private val finish = CountDownLatch(1)
    private var systemLookups = 0

    private fun network(vararg entries: DnsOverride) = Network(
        entries.toList(),
        system = Dns { systemLookups++; listOf(InetAddress.getByName("127.0.0.1")) },
    ) { plainHttp { first.address.port } }

    private fun to(address: String, domain: String = "llm.example.com") = DnsOverride(domain, address)

    private fun get(network: Network, path: String = "/"): String =
        network.client.newCall(Request.Builder().url("https://llm.example.com$path").build()).execute().use { it.body.string() }

    @Before fun start() {
        for ((server, name) in listOf(first to "first", second to "second")) {
            server.executor = Executors.newCachedThreadPool()
            server.createContext("/") { exchange ->
                hosts += exchange.requestHeaders.getFirst("Host")
                clientPorts += exchange.remoteAddress.port
                if (exchange.requestURI.path == "/slow") {
                    arrived.countDown()
                    finish.await(10, TimeUnit.SECONDS)
                }
                val body = name.toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.start()
        }
    }

    @After fun stop() {
        finish.countDown()
        first.stop(0)
        second.stop(0)
    }

    @Test fun `system is asked if nothing matches`() {
        assertEquals("first", get(network()))
        assertEquals("first", get(network(to("127.0.0.2", "other.example.com"))))
        assertEquals("first", get(network(to("127.0.0.2").copy(enabled = false))))
        assertTrue(systemLookups > 0)
        val result = network().dns.resolve("llm.example.com")
        assertFalse(result.isOverride)
    }

    @Test fun `override decides and the name stays in the request`() {
        assertEquals("second", get(network(to("127.0.0.2"))))
        assertEquals("second", get(network(to("127.0.0.2", "*.example.com"))))
        assertEquals(setOf("llm.example.com:${first.address.port}"), hosts.toSet())
        assertTrue(network(to("127.0.0.2")).dns.resolve("LLM.example.com").isOverride)
        assertEquals(0, systemLookups)
    }

    @Test fun `system is never the second choice`() {
        val network = network(to("127.0.0.3")) // nothing listens there, but the system's answer would work
        assertThrows(IOException::class.java) { get(network) }
        val config = LlmConfig(ServerAddress.parse("https://llm.example.com")!!, "your-model-name", 1000, 1000, 1000)
        val error = assertThrows(BackendException::class.java) { LlmBackend(network, 1).health(config, Cancellation()) }
        assertEquals(Reason.UNREACHABLE, error.reason)
        assertEquals(0, systemLookups)
        assertTrue(hosts.isEmpty())
    }

    @Test fun `connections are reused until the list changes`() {
        val network = network(to("127.0.0.1"))
        repeat(3) { assertEquals("first", get(network)) }
        assertEquals(1, clientPorts.distinct().size)
        network.setOverrides(listOf(to("127.0.0.2")))
        assertEquals("second", get(network))
        network.setOverrides(emptyList())
        assertEquals("first", get(network))
        assertEquals(3, clientPorts.distinct().size)
    }

    @Test fun `connection that was busy during the change isn't reused`() {
        val network = network(to("127.0.0.1"))
        var answer = ""
        val slow = thread { answer = get(network, "/slow") }
        assertTrue(arrived.await(10, TimeUnit.SECONDS))
        network.setOverrides(listOf(to("127.0.0.2")))
        finish.countDown()
        slow.join()
        assertEquals("the running request may finish", "first", answer)
        assertEquals("second", get(network))
    }
}
