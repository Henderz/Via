package com.via.link

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.via.link.client.ChatMessage
import com.via.link.client.ChatOptions
import com.via.link.client.Reason
import com.via.link.client.Role
import com.via.link.ipc.ChatCodec
import okhttp3.Dns
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Uses plain HTTP to a server in this process. HTTPS and certificates are tested on the emulator. */
@RunWith(RobolectricTestRunner::class)
class LlmBackendTest {
    private class Received(val method: String, val path: String, val headers: Map<String, List<String>>, val body: String)

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val received = CopyOnWriteArrayList<Received>()
    private val finish = CountDownLatch(1)
    private var answer: (HttpExchange) -> Unit = { it.answer(200, """{"status":"ok"}""") }
    private var failingLookups = 0
    private var failingConnections = 0

    private val loopback = listOf(InetAddress.getByName("127.0.0.1"))

    private fun network(system: Dns) = Network(emptyList(), system) {
        plainHttp { if (failingConnections-- > 0) 1 else server.address.port } // nothing listens on port 1
    }

    private val backend = LlmBackend(
        network {
            if (failingLookups-- > 0) throw UnknownHostException()
            loopback
        },
        dnsRetryDelayMs = 1,
    )
    private val config = LlmConfig(ServerAddress.parse("https://llm.example.com/v1")!!, "your-model-name", 1000, 1000, 1500)
    private val request = ChatCodec.Request(listOf(ChatMessage(Role.SYSTEM, "sys"), ChatMessage(Role.USER, "hi")), ChatOptions())

    @Before fun start() {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            received += Received(exchange.requestMethod, exchange.requestURI.toString(), exchange.requestHeaders.toMap(),
                exchange.requestBody.readBytes().decodeToString())
            answer(exchange)
        }
        server.start()
    }

    @After fun stop() {
        finish.countDown()
        server.stop(0)
    }

    private fun HttpExchange.answer(code: Int, body: String) {
        val bytes = body.toByteArray()
        sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }

    private fun answerWith(code: Int, body: String) { answer = { it.answer(code, body) } }
    private fun error(code: Int, type: String, message: String) =
        answerWith(code, """{"error":{"code":$code,"message":"$message","type":"$type"}}""")
    private fun content(text: String, finish: String = "stop", extra: String = "") =
        answerWith(200, """{"choices":[{"finish_reason":"$finish","message":{"role":"assistant","content":${JSONObject.quote(text)}$extra}}]}""")

    private fun health() = backend.health(config, Cancellation())
    private fun chat(request: ChatCodec.Request = this.request) = backend.chat(config, request, Cancellation())
    private fun assertFails(reason: Reason, block: () -> Unit) =
        assertEquals(reason, assertThrows(BackendException::class.java) { block() }.reason)

    // status

    @Test fun `ready only with 200 and status ok`() {
        assertEquals(Health.READY, health())
        assertEquals("GET /health", received.single().run { "$method $path" })
        answerWith(200, """{"status":"no slot"}""")
        assertFails(Reason.SERVER_ERROR) { health() }
        answerWith(200, "<html>ok</html>")
        assertFails(Reason.SERVER_ERROR) { health() }
    }

    @Test fun `503 means loading`() {
        error(503, "unavailable_error", "Loading model")
        assertEquals(Health.LOADING, health())
        answerWith(503, "")
        assertEquals(Health.LOADING, health())
    }

    @Test fun `other status codes are errors and not retried`() {
        for (code in listOf(401, 404, 500, 502)) {
            received.clear()
            answerWith(code, """{"status":"ok"}""")
            assertFails(Reason.SERVER_ERROR) { health() }
            assertEquals(1, received.size)
        }
    }

    @Test fun `redirects are not followed`() {
        for (code in listOf(301, 302, 307, 308)) {
            received.clear()
            answer = { it.responseHeaders.add("Location", "/elsewhere"); it.answer(code, "") }
            assertFails(Reason.REDIRECTED) { health() }
            assertFails(Reason.REDIRECTED) { chat() }
            assertFalse(received.any { it.path == "/elsewhere" })
        }
    }

    // retry

    @Test fun `failed lookup or connection is tried once more`() {
        failingLookups = 1
        assertEquals(Health.READY, health())
        failingLookups = 2
        assertFails(Reason.DNS) { health() }
        assertEquals("not tried more than twice", 0, failingLookups)
        failingLookups = 0
        failingConnections = 1
        assertEquals(Health.READY, health())
        failingConnections = 2
        assertFails(Reason.UNREACHABLE) { health() }
        failingConnections = 0
    }

    @Test fun `status is retried after a timeout but chat is never sent twice`() {
        answer = { finish.await(10, TimeUnit.SECONDS) }
        assertFails(Reason.TIMEOUT) { health() }
        assertEquals(2, received.size)
        received.clear()
        assertFails(Reason.TIMEOUT) { chat() }
        assertEquals(1, received.size)
    }

    @Test fun `chat is not sent twice if the connection breaks`() {
        answer = { it.close() }
        assertFails(Reason.CONNECTION_LOST) { chat() }
        assertEquals(1, received.size)
    }

    @Test fun `time limit is for the whole reply`() {
        answer = {
            it.sendResponseHeaders(200, 0)
            // always sends something before a limit for single parts would be reached
            try {
                while (!finish.await(200, TimeUnit.MILLISECONDS)) it.responseBody.apply { write(' '.code); flush() }
            } catch (_: java.io.IOException) {
            }
        }
        val start = System.nanoTime()
        assertFails(Reason.TIMEOUT) { chat() }
        assertTrue((System.nanoTime() - start) / 1e9 < 5)
    }

    private fun seconds(block: () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1e9
    }

    @Test fun `app can choose its own time limit`() {
        answer = { finish.await(10, TimeUnit.SECONDS) }
        val longer = LlmConfig(config.address, config.model, 1000, 1000, 60_000)
        val shorter = ChatCodec.Request(request.messages, ChatOptions(replyTimeoutSeconds = 1))
        assertTrue(seconds { assertFails(Reason.TIMEOUT) { backend.chat(longer, shorter, Cancellation()) } } < 3)
        // and a longer one than in the settings, which is 1.5 s here
        answer = { Thread.sleep(2500); it.answer(200, """{"choices":[{"message":{"content":"late"}}]}""") }
        assertEquals("late", chat(ChatCodec.Request(request.messages, ChatOptions(replyTimeoutSeconds = 20))).text)
    }

    @Test fun `status check has a limit for everything together`() {
        fun limited(lookUp: () -> Unit): LlmBackend {
            var known = 0L
            val system = Dns {
                // like Android, which remembers a result for 2 s
                if (System.nanoTime() - known > 2e9) lookUp()
                known = System.nanoTime()
                loopback
            }
            return LlmBackend(network(system), dnsRetryDelayMs = 1, healthLimitMs = 2500)
        }
        val slow = LlmConfig(config.address, config.model, 1400, 1000, 1500)
        answer = { finish.await(10, TimeUnit.SECONDS) }
        // the second try only gets what is left: 1.1 s instead of 1.4 s
        assertEquals(2.5, seconds { assertFails(Reason.TIMEOUT) { limited { }.health(slow, Cancellation()) } }, 0.25)
        assertEquals(2, received.size)
        assertEquals(2.5, seconds { assertFails(Reason.DNS) { limited { Thread.sleep(5000) }.health(slow, Cancellation()) } }, 0.25)
        // looking up the name and waiting for the answer share the limit of one try
        received.clear()
        assertTrue(seconds { assertFails(Reason.TIMEOUT) { limited { Thread.sleep(900) }.health(slow, Cancellation()) } } < 2.8)
    }

    // chat

    @Test fun `sends only what is expected`() {
        content("Hello")
        val options = ChatOptions(maxTokens = 7, temperature = 0.5, topP = 0.9, replyTimeoutSeconds = 30)
        assertEquals("Hello", chat(ChatCodec.Request(request.messages, options)).text)
        val sent = received.single()
        assertEquals("POST /v1/chat/completions", "${sent.method} ${sent.path}")
        assertEquals(listOf("ViaLink"), sent.headers["User-agent"])
        assertFalse(sent.headers.containsKey("Authorization"))
        val json = JSONObject(sent.body)
        assertEquals(setOf("model", "messages", "stream", "chat_template_kwargs", "reasoning_effort", "max_tokens", "temperature", "top_p"), json.keys().asSequence().toSet())
        assertEquals("your-model-name", json.get("model"))
        assertEquals(false, json.get("stream"))
        assertEquals(false, json.getJSONObject("chat_template_kwargs").get("enable_thinking"))
        assertEquals("clears the server's own effort, which can conflict", "none", json.get("reasoning_effort"))
        assertEquals("""[{"role":"system","content":"sys"},{"role":"user","content":"hi"}]""", json.getJSONArray("messages").toString())
    }

    @Test fun `thinking can be left to the server`() {
        content("<think>secret</think>Hello", extra = ""","reasoning_content":"secret"""")
        val server = LlmConfig(config.address, config.model, 1000, 1000, 1500, Thinking.SERVER)
        assertEquals("Hello", backend.chat(server, request, Cancellation()).text)
        assertEquals(setOf("model", "messages", "stream"), JSONObject(received.single().body).keys().asSequence().toSet())
    }

    private fun sentWith(extra: String, config: LlmConfig = this.config, options: ChatOptions = ChatOptions()): JSONObject {
        received.clear()
        content("Hello")
        backend.chat(config, ChatCodec.Request(request.messages, options.copy(extraJson = extra)), Cancellation())
        return JSONObject(received.single().body)
    }

    @Test fun `app's parameters come first`() {
        val json = sentWith("""{"top_k":20,"max_tokens":9,"response_format":{"type":"json_object"}}""", options = ChatOptions(maxTokens = 7, topP = 0.5))
        assertEquals(20, json.get("top_k"))
        assertEquals(9, json.get("max_tokens"))
        assertEquals(0.5, json.get("top_p"))
        assertEquals("json_object", json.getJSONObject("response_format").get("type"))
        assertEquals("your-model-name", json.get("model"))
        assertEquals("the default still applies", "none", json.get("reasoning_effort"))
    }

    @Test fun `app's settings for thinking are never mixed with the default`() {
        var json = sentWith("""{"reasoning_effort":"low"}""")
        assertEquals("low", json.get("reasoning_effort"))
        assertFalse(json.has("chat_template_kwargs"))

        for (own in listOf("""{"enable_thinking":true}""", """{"reasoning_effort":"high"}""")) {
            json = sentWith("""{"chat_template_kwargs":$own}""")
            assertEquals(own, json.getJSONObject("chat_template_kwargs").toString())
            assertFalse(json.has("reasoning_effort"))
        }

        json = sentWith("""{"chat_template_kwargs":{"other":1}}""")
        assertEquals(1, json.getJSONObject("chat_template_kwargs").get("other"))
        assertEquals(false, json.getJSONObject("chat_template_kwargs").get("enable_thinking"))
        assertEquals("none", json.get("reasoning_effort"))
    }

    @Test fun `connection test knows the HTTP code`() {
        answer = { if (it.requestURI.path == "/health") it.answer(200, """{"status":"ok"}""") else it.answer(500, "") }
        assertEquals(500, ConnectionTest(backend).run(config, Cancellation()).last().httpCode)
    }

    @Test fun `too long conversation has its own reason`() {
        error(400, "exceed_context_size_error", "request (9000 tokens) exceeds the available context size (8192 tokens), try increasing it")
        assertFails(Reason.CONVERSATION_TOO_LONG) { chat() }
        error(500, "server_error", "Context size has been exceeded.")
        assertFails(Reason.CONVERSATION_TOO_LONG) { chat() }
        error(400, "invalid_request_error", "the request exceeds the available context size. try increasing the context size")
        assertFails(Reason.CONVERSATION_TOO_LONG) { chat() }
        error(400, "invalid_request_error", "something else")
        assertFails(Reason.SERVER_ERROR) { chat() }
        assertEquals("nothing is retried or shortened", 4, received.size)
    }

    @Test fun `loading model and busy server have their own reasons`() {
        error(503, "unavailable_error", "Loading model")
        assertFails(Reason.MODEL_LOADING) { chat() }
        error(503, "unavailable_error", "no slot available")
        assertFails(Reason.BUSY) { chat() }
    }

    @Test fun `tells if the reply was cut off`() {
        content("Hello", finish = "length")
        assertTrue(chat().truncated)
        content("Hello")
        assertFalse(chat().truncated)
    }

    @Test fun `reasoning is never returned`() {
        content("Hello", extra = ""","reasoning_content":"secret"""")
        assertEquals("Hello", chat().text)
        content("", extra = ""","reasoning_content":"secret"""")
        assertFails(Reason.NO_ANSWER) { chat() }
        content("<think>never finished", finish = "length")
        assertFails(Reason.NO_ANSWER) { chat() }
    }

    @Test fun `large reply arrives complete`() {
        val text = "ü".repeat(1_000_000)
        content(text)
        assertEquals(text, chat().text)
    }

    @Test fun `strange answers don't crash`() {
        for (body in listOf("", "[]", "{}", """{"choices":[]}""", """{"choices":[5]}""", "null")) {
            answerWith(200, body)
            assertFails(Reason.SERVER_ERROR) { chat() }
        }
        answerWith(200, """{"choices":[{"message":{"content":null}}]}""")
        assertFails(Reason.NO_ANSWER) { chat() }
    }

    @Test fun `cancelling stops waiting at once`() {
        val arrived = CountDownLatch(1)
        answer = { arrived.countDown(); finish.await(10, TimeUnit.SECONDS) }
        val cancellation = Cancellation()
        thread { arrived.await(); cancellation.cancel() }
        assertThrows(CancelledException::class.java) {
            backend.chat(LlmConfig(config.address, config.model, 1000, 1000, 60_000), request, cancellation)
        }
        assertThrows(CancelledException::class.java) { backend.health(config, cancellation) }
        assertEquals(1, received.size)
    }

    // connection test in the settings

    private fun connectionTest() = ConnectionTest(backend).run(config, Cancellation()).map { "${it.step} ${it.outcome} ${it.reason ?: ""}".trim() }

    @Test fun `connection test shows how far it got`() {
        answer = { if (it.requestURI.path == "/health") it.answer(200, """{"status":"ok"}""") else it.answer(200, """{"choices":[{"message":{"content":"Yellow"}}]}""") }
        assertEquals(listOf("ADDRESS PASSED", "CERTIFICATE PASSED", "HEALTH PASSED", "CHAT PASSED"), connectionTest())
        answer = { if (it.requestURI.path == "/health") it.answer(200, """{"status":"ok"}""") else it.answer(500, "") }
        assertEquals(listOf("ADDRESS PASSED", "CERTIFICATE PASSED", "HEALTH PASSED", "CHAT FAILED SERVER_ERROR"), connectionTest())
        answerWith(503, "")
        assertEquals(listOf("ADDRESS PASSED", "CERTIFICATE PASSED", "HEALTH FAILED MODEL_LOADING", "CHAT NOT_RUN"), connectionTest())
        failingLookups = 2
        assertEquals(listOf("ADDRESS FAILED DNS", "CERTIFICATE NOT_RUN", "HEALTH NOT_RUN", "CHAT NOT_RUN"), connectionTest())
    }
}
