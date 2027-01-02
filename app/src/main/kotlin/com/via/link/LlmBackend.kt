package com.via.link

import com.via.link.client.Reason
import com.via.link.ipc.ChatCodec
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.security.cert.CertPathValidatorException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/** More than the apps get to know, only shown in Via Link's own settings. */
internal enum class CertificateProblem { NOT_TRUSTED, EXPIRED, WRONG_NAME, NO_HTTPS }

/** Never has the original exception as its cause, because that can contain the server's address or text. */
internal class BackendException(val reason: Reason, val certificate: CertificateProblem? = null, val httpCode: Int? = null) : Exception(reason.name)

internal class CancelledException : Exception()

internal enum class Health { READY, LOADING }

/** Talks to a llama.cpp server. Only uses GET /health and POST /v1/chat/completions. */
internal class LlmBackend(
    private val network: Network,
    private val dnsRetryDelayMs: Long = 2500,
    private val healthLimitMs: Long = 8000,
) {
    /** The time limit in the settings is for each of the two attempts, [healthLimitMs] for everything together. */
    fun health(config: LlmConfig, cancellation: Cancellation): Health {
        val end = now() + healthLimitMs
        return retryOnce(cancellation, alsoAfterSending = true, end) {
            val limit = config.statusTimeoutMs
            val response = exchange(config.address.health, limit, limit, null, cancellation, minOf(end, now() + limit))
            when {
                response.code == 503 -> Health.LOADING
                response.code == 200 && response.json()?.opt("status") == "ok" -> Health.READY
                else -> throw failure(response)
            }
        }
    }

    fun chat(config: LlmConfig, request: ChatCodec.Request, cancellation: Cancellation): ChatCodec.Reply {
        val body = requestBody(config, request)
        // an app can choose its own limit, this is never sent to the server
        val replyTimeoutMs = request.options.replyTimeoutSeconds?.let { it * 1000 } ?: config.replyTimeoutMs
        val response = retryOnce(cancellation) {
            exchange(config.address.chat, config.connectTimeoutMs, replyTimeoutMs, body, cancellation)
        }
        if (response.code != 200) throw failure(response)
        return parseReply(response)
    }

    private fun requestBody(config: LlmConfig, request: ChatCodec.Request): ByteArray {
        val messages = JSONArray()
        for (message in request.messages) {
            messages.put(JSONObject().put("role", message.role.wire).put("content", message.text))
        }
        val json = JSONObject()
            .put("model", config.model)
            .put("messages", messages)
            .put("stream", false)
        request.options.maxTokens?.let { json.put("max_tokens", it) }
        request.options.temperature?.let { json.put("temperature", it) }
        request.options.topP?.let { json.put("top_p", it) }

        // What the app passes on replaces everything above. ChatCodec already refused the names it may not set
        val extra = request.options.extraJson?.let(ChatCodec::parseExtra) ?: JSONObject()
        for (name in extra.keys()) json.put(name, extra.get(name))

        // A mix of the app's and Via Link's settings for thinking could conflict, so it's one or the other
        val template = json.optJSONObject("chat_template_kwargs")
        val appDecides = json.has("reasoning_effort") || template?.has("enable_thinking") == true || template?.has("reasoning_effort") == true
        if (config.thinking == Thinking.OFF && !appDecides) {
            // Both are needed: the first is for older servers. The second also clears an effort that the server was started
            // with, because some models answer "thinking off" together with an effort with an error
            json.put("chat_template_kwargs", (template ?: JSONObject()).put("enable_thinking", false))
            json.put("reasoning_effort", "none")
        }
        return json.toString().toByteArray()
    }

    private fun parseReply(response: Response): ChatCodec.Reply {
        val choice = response.json()?.optJSONArray("choices")?.optJSONObject(0) ?: throw BackendException(Reason.SERVER_ERROR)
        // reasoning_content is deliberately not read
        val content = choice.optJSONObject("message")?.opt("content") as? String ?: ""
        val answer = Reasoning.remove(content)
        if (answer.isBlank()) throw BackendException(Reason.NO_ANSWER)
        return ChatCodec.Reply(answer, truncated = choice.opt("finish_reason") == "length")
    }

    private fun failure(response: Response): BackendException {
        val error = response.json()?.optJSONObject("error")
        val message = error?.opt("message") as? String ?: ""
        val reason = when {
            response.code in 300..399 -> Reason.REDIRECTED
            error?.opt("type") == "exceed_context_size_error" -> Reason.CONVERSATION_TOO_LONG
            // the same problem in older versions, and when the context fills up while answering
            CONTEXT_MESSAGES.any { message.contains(it, ignoreCase = true) } -> Reason.CONVERSATION_TOO_LONG
            message.contains("no slot available", ignoreCase = true) -> Reason.BUSY
            response.code == 503 -> Reason.MODEL_LOADING
            response.code == 413 -> Reason.TOO_LARGE
            else -> Reason.SERVER_ERROR
        }
        return BackendException(reason, httpCode = response.code)
    }

    /** Retries only if nothing was sent or if it is a status check, so that no reply is generated twice. */
    private fun <T> retryOnce(
        cancellation: Cancellation,
        alsoAfterSending: Boolean = false,
        end: Long = Long.MAX_VALUE,
        attempt: () -> T,
    ): T {
        try {
            return attempt()
        } catch (e: BackendException) {
            val delay = when (e.reason) {
                // Android remembers a failed lookup for 2 s, so trying again sooner would just repeat it
                Reason.DNS -> dnsRetryDelayMs
                Reason.UNREACHABLE -> minOf(500, dnsRetryDelayMs)
                Reason.TIMEOUT, Reason.CONNECTION_LOST -> if (alsoAfterSending) 0 else throw e
                else -> throw e
            }
            // with less time than this, a second attempt would only hide the real reason
            if (end - now() < delay + MIN_ATTEMPT_MS) throw e
            cancellation.sleep(delay)
        }
        if (cancellation.isCancelled) throw CancelledException()
        return attempt()
    }

    private class Response(val code: Int, private val body: ByteArray) {
        fun json(): JSONObject? = try {
            JSONObject(String(body, Charsets.UTF_8))
        } catch (_: JSONException) {
            null
        }
    }

    /**
     * One request. [replyTimeoutMs] is the limit for everything after connecting, not only for each part of the answer.
     * [end] is when all of it has to be finished.
     */
    private fun exchange(
        url: HttpUrl,
        connectTimeoutMs: Int,
        replyTimeoutMs: Int,
        body: ByteArray?,
        cancellation: Cancellation,
        end: Long = Long.MAX_VALUE,
    ): Response {
        fun atMost(ms: Int) = minOf(ms.toLong(), end - now()).coerceAtLeast(1) // 0 would mean no limit
        if (cancellation.isCancelled) throw CancelledException()
        lookUp(url.host, atMost(connectTimeoutMs))

        val request = Request.Builder().url(url)
            .header("Accept-Encoding", "identity")
            .header("User-Agent", "ViaLink")
            .apply { if (body != null) post(OneShotBody(body)) }
            .build()

        val timedOut = AtomicBoolean()
        val connected = AtomicBoolean()
        val watchdog = AtomicReference<Future<*>>()
        fun giveUpAfter(call: Call, ms: Long) {
            val next = TIMER.schedule({
                timedOut.set(true)
                THREADS.execute(call::cancel)
            }, ms, TimeUnit.MILLISECONDS)
            watchdog.getAndSet(next)?.cancel(false)
        }

        val call = network.client.newBuilder()
            .connectTimeout(atMost(connectTimeoutMs), TimeUnit.MILLISECONDS)
            .readTimeout(atMost(replyTimeoutMs), TimeUnit.MILLISECONDS)
            .writeTimeout(atMost(replyTimeoutMs), TimeUnit.MILLISECONDS)
            .eventListener(object : EventListener() {
                override fun connectionAcquired(call: Call, connection: Connection) {
                    connected.set(true)
                    giveUpAfter(call, atMost(replyTimeoutMs))
                }
            })
            .build()
            .newCall(request)
        cancellation.onCancel { call.cancel() }
        giveUpAfter(call, atMost(2 * connectTimeoutMs)) // also covers the TLS handshake
        try {
            call.execute().use { response ->
                val limit = if (response.code == 200) MAX_BODY_BYTES else MAX_ERROR_BYTES
                return Response(response.code, readLimited(response.body.byteStream(), limit) {
                    timedOut.get() || cancellation.isCancelled
                })
            }
        } catch (e: IOException) {
            throw translate(e, cancellation, timedOut.get(), connected.get())
        } finally {
            watchdog.get().cancel(false)
            cancellation.onCancel { }
        }
    }

    /** Keeps OkHttp from sending it a second time if the connection breaks, or the reply would be generated twice. */
    private class OneShotBody(private val bytes: ByteArray) : RequestBody() {
        override fun contentType() = JSON
        override fun contentLength() = bytes.size.toLong()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            sink.write(bytes)
        }
    }

    private fun translate(e: Exception, cancellation: Cancellation, timedOut: Boolean, connected: Boolean): Exception {
        val causes = generateSequence<Throwable>(e) { it.cause }.take(10).toList()
        val certificate = when {
            causes.any { it is CertificateExpiredException || it is CertificateNotYetValidException } -> CertificateProblem.EXPIRED
            causes.any { it is SSLPeerUnverifiedException } -> CertificateProblem.WRONG_NAME
            causes.any { it is CertificateException || it is CertPathValidatorException } -> CertificateProblem.NOT_TRUSTED
            !connected && e is SSLException -> CertificateProblem.NO_HTTPS
            else -> null
        }
        return when {
            cancellation.isCancelled -> CancelledException()
            timedOut || e is SocketTimeoutException -> BackendException(if (connected) Reason.TIMEOUT else Reason.UNREACHABLE)
            certificate != null -> BackendException(Reason.CERTIFICATE, certificate)
            e is UnknownHostException -> BackendException(Reason.DNS)
            e is BodyTooLargeException -> BackendException(Reason.TOO_LARGE)
            else -> BackendException(if (connected) Reason.CONNECTION_LOST else Reason.UNREACHABLE)
        }
    }

    /**
     * Separate from connecting, because Android has no time limit for it. The system remembers the result for 2 s, so
     * that OkHttp gets it at once.
     */
    private fun lookUp(host: String, timeoutMs: Long) {
        val lookup = THREADS.submit { network.dns.lookup(host) }
        try {
            lookup.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: ExecutionException) {
            throw BackendException(Reason.DNS)
        } catch (_: TimeoutException) {
            lookup.cancel(true)
            throw BackendException(Reason.DNS)
        }
    }

    private class BodyTooLargeException : IOException()

    /** Checks [isStopped] itself too, in case the server keeps sending and closing the connection isn't enough. */
    private fun readLimited(stream: InputStream, limit: Int, isStopped: () -> Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = stream.read(buffer)
            if (isStopped()) throw IOException("Stopped")
            if (count < 0) return out.toByteArray()
            if (out.size() + count > limit) throw BodyTooLargeException()
            out.write(buffer, 0, count)
        }
    }

    private companion object {
        const val MAX_BODY_BYTES = 16 * 1024 * 1024 // more than a reply may have, because it can include reasoning
        const val MAX_ERROR_BYTES = 256 * 1024
        val JSON = "application/json".toMediaType()
        const val MIN_ATTEMPT_MS = 1000
        fun now() = System.nanoTime() / 1_000_000
        val CONTEXT_MESSAGES = listOf(
            "exceeds the available context size",
            "larger than the max context size",
            "context size has been exceeded",
        )
        val TIMER = ScheduledThreadPoolExecutor(1) { Thread(it).apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }
        val THREADS = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
    }
}

/** The server normally returns reasoning in its own field. This removes it if it ends up in the reply anyway. */
internal object Reasoning {
    private val OPEN = Regex("""^\s*(<think>|<thinking>|\[THINK])""")
    private val CLOSE = Regex("""</think>|</thinking>|\[/THINK]""")

    fun remove(content: String): String {
        val open = OPEN.find(content)
        // Some templates already contain the opening tag, so that only the closing one is in the reply
        val close = CLOSE.find(content, open?.range?.last ?: 0)
        return when {
            close != null && (open != null || !content.take(close.range.first).contains("<think")) ->
                content.substring(close.range.last + 1).trimStart()
            open != null -> "" // never finished thinking
            else -> content
        }
    }
}
