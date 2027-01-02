package com.via.link.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.via.link.ipc.ChatCodec
import com.via.link.ipc.ILlmService
import com.via.link.ipc.IViaCallback
import com.via.link.ipc.IViaLink
import com.via.link.ipc.Pipes
import com.via.link.ipc.Protocol
import com.via.link.ipc.Signers
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Uses services of the Via Link app. Needs no permission. Nothing is sent unless Via Link is installed and signed with
 * the same key as this app.
 *
 * One instance can be kept for as long as needed. It is only connected to Via Link while a call is running.
 * Results are delivered on [callbackExecutor], by default the main thread.
 */
class ViaLink(
    context: Context,
    private val callbackExecutor: Executor = Handler(Looper.getMainLooper()).let { handler -> Executor { handler.post(it) } },
) : Closeable {
    private val context = context.applicationContext ?: context

    // Everything below is only used on this single thread
    private val worker = ScheduledThreadPoolExecutor(1).apply {
        setKeepAliveTime(10, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
        removeOnCancelPolicy = true
    }
    private val pipeThreads = Executors.newCachedThreadPool()
    private val calls = LinkedHashMap<String, Call>()
    private var connection: Connection? = null
    private var llmService: ILlmService? = null
    private var closed = false

    /** Only looks at what is installed on the phone, and doesn't contact Via Link. */
    fun availability(): Availability {
        // Via Link itself needs Android 12
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return Availability.UNSUPPORTED_ANDROID
        val packages = context.packageManager
        return when {
            Signers.of(packages, Protocol.PACKAGE).isEmpty() -> Availability.NOT_INSTALLED
            !Signers.same(packages, Protocol.PACKAGE, context.packageName) -> Availability.WRONG_SIGNATURE
            else -> Availability.READY_TO_CONNECT
        }
    }

    val llm: LlmClient = object : LlmClient {
        override fun status(onResult: (LlmStatus) -> Unit): ViaCall = StatusCall(onResult).also(::start)

        override fun chat(messages: List<ChatMessage>, options: ChatOptions, onResult: (ChatResult) -> Unit): ViaCall =
            ChatCall(messages.toList(), options, onResult).also(::start)
    }

    /** Cancels everything that is still running. The instance can't be used afterwards. */
    override fun close() {
        worker.execute {
            closed = true
            calls.values.toList().forEach { it.cancelOnWorker() }
            disconnect()
        }
    }

    private fun start(call: Call) = worker.execute {
        val problem = if (closed) Reason.CLOSED else problemWithVia()
        when {
            call.isFinished -> Unit // already cancelled
            problem != null -> call.fail(problem)
            else -> {
                calls[call.id] = call
                val service = llmService
                if (service != null) send(call, service) else if (connection == null) connect()
            }
        }
    }

    private fun problemWithVia(): Reason? = when (availability()) {
        Availability.READY_TO_CONNECT -> null
        Availability.NOT_INSTALLED -> Reason.NOT_INSTALLED
        Availability.WRONG_SIGNATURE -> Reason.WRONG_SIGNATURE
        Availability.UNSUPPORTED_ANDROID -> Reason.UNSUPPORTED_ANDROID
    }

    private fun connect() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return // can't happen, see problemWithVia
        // The exact component, so that no other app can answer
        val intent = Intent().setComponent(ComponentName(Protocol.PACKAGE, Protocol.SERVICE_CLASS))
        val new = Connection()
        connection = new
        val started = try {
            context.bindService(intent, Context.BIND_AUTO_CREATE, worker, new)
        } catch (_: SecurityException) {
            false
        }
        if (!started) return failAll(Reason.VIA_LINK_UNAVAILABLE)
        worker.schedule({
            if (connection === new && llmService == null) failAll(Reason.VIA_LINK_UNAVAILABLE)
        }, CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun disconnect() {
        connection?.let {
            try {
                context.unbindService(it)
            } catch (_: IllegalArgumentException) {
                // was never connected
            }
        }
        connection = null
        llmService = null
    }

    private fun failAll(reason: Reason) {
        val failed = calls.values.toList()
        calls.clear()
        disconnect()
        failed.forEach { it.fail(reason) }
    }

    private fun send(call: Call, service: ILlmService) {
        try {
            call.send(service)
        } catch (_: RemoteException) {
            failAll(Reason.DISCONNECTED)
        } catch (_: ChatCodec.InvalidException) {
            finish(call) { call.fail(Reason.INVALID_REQUEST) }
        } catch (_: Pipes.TooLargeException) {
            finish(call) { call.fail(Reason.TOO_LARGE) }
        } catch (_: IOException) {
            finish(call) { call.fail(Reason.DISCONNECTED) }
        }
    }

    /** Runs [deliver] if the call is still waiting for a result, and disconnects if it was the last one. */
    private fun finish(call: Call, deliver: () -> Unit) {
        if (calls.remove(call.id) == null) return
        deliver()
        if (calls.isEmpty()) disconnect()
    }

    private inner class Connection : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (connection !== this) return
            // Checked again, because Via Link could have been replaced since the first check
            problemWithVia()?.let { return failAll(it) }
            val service = try {
                IViaLink.Stub.asInterface(binder).getService(Protocol.SERVICE_LLM, Protocol.LLM_VERSION)
            } catch (_: SecurityException) {
                return failAll(Reason.REFUSED)
            } catch (_: RemoteException) {
                return failAll(Reason.DISCONNECTED)
            } ?: return failAll(Reason.UNSUPPORTED_SERVICE)
            val llm = ILlmService.Stub.asInterface(service)
            llmService = llm
            for (call in calls.values.toList()) if (calls.containsKey(call.id)) send(call, llm)
        }

        override fun onServiceDisconnected(name: ComponentName) = lost(Reason.DISCONNECTED)
        override fun onBindingDied(name: ComponentName) = lost(Reason.DISCONNECTED)
        override fun onNullBinding(name: ComponentName) = lost(Reason.VIA_LINK_UNAVAILABLE)

        private fun lost(reason: Reason) {
            if (connection === this) failAll(reason)
        }
    }

    private abstract inner class Call : ViaCall, IViaCallback.Stub() {
        val id: String = UUID.randomUUID().toString()
        private val finished = AtomicBoolean()
        val isFinished get() = finished.get()

        abstract fun send(service: ILlmService)
        abstract fun fail(reason: Reason)
        abstract fun deliverCancelled()

        /** Makes sure that there is only ever one result, also if a reply arrives while cancelling. */
        protected fun deliverOnce(block: () -> Unit) {
            if (finished.compareAndSet(false, true)) callbackExecutor.execute(block)
        }

        override fun cancel() {
            deliverCancelled() // at once, without waiting for Via Link
            worker.execute { cancelOnWorker() }
        }

        fun cancelOnWorker() {
            deliverCancelled()
            finish(this) {
                try {
                    llmService?.cancel(id)
                } catch (_: RemoteException) {
                    // Via Link is gone, so there is nothing left to cancel
                }
            }
        }

        override fun onStatus(status: Int, reason: Int) = Unit
        override fun onReply(reply: ParcelFileDescriptor) = reply.close()
        override fun onFailed(reason: Int) = worker.execute { finish(this) { fail(Reason.of(reason)) } }
    }

    private inner class StatusCall(private val onResult: (LlmStatus) -> Unit) : Call() {
        override fun send(service: ILlmService) = service.status(id, this)
        override fun fail(reason: Reason) = deliverOnce { onResult(LlmStatus.Unavailable(reason)) }
        override fun deliverCancelled() = deliverOnce { }

        override fun onStatus(status: Int, reason: Int) = worker.execute {
            finish(this) {
                val result = when (status) {
                    Protocol.STATUS_READY -> LlmStatus.Ready
                    Protocol.STATUS_LOADING -> LlmStatus.Loading
                    else -> LlmStatus.Unavailable(Reason.of(reason))
                }
                deliverOnce { onResult(result) }
            }
        }
    }

    private inner class ChatCall(
        private val messages: List<ChatMessage>,
        private val options: ChatOptions,
        private val onResult: (ChatResult) -> Unit,
    ) : Call() {
        override fun fail(reason: Reason) = deliverOnce { onResult(ChatResult.Failed(reason)) }
        override fun deliverCancelled() = deliverOnce { onResult(ChatResult.Cancelled) }

        override fun send(service: ILlmService) {
            val bytes = ChatCodec.encodeRequest(messages, options)
            if (bytes.size > Protocol.MAX_REQUEST_BYTES) throw Pipes.TooLargeException()
            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
            try {
                readEnd.use { service.chat(id, it, this) }
            } catch (e: RemoteException) {
                writeEnd.close()
                throw e
            }
            pipeThreads.execute {
                try {
                    Pipes.write(writeEnd, bytes, PIPE_TIMEOUT_MS) { isFinished }
                } catch (_: IOException) {
                    // Via Link stopped reading, and reports the reason itself
                }
            }
        }

        override fun onReply(reply: ParcelFileDescriptor) = pipeThreads.execute {
            val result = try {
                val decoded = ChatCodec.decodeReply(Pipes.read(reply, Protocol.MAX_REPLY_BYTES, PIPE_TIMEOUT_MS) { isFinished })
                ChatResult.Reply(decoded.text, decoded.truncated)
            } catch (_: IOException) {
                ChatResult.Failed(Reason.DISCONNECTED)
            } catch (_: ChatCodec.InvalidException) {
                ChatResult.Failed(Reason.DISCONNECTED) // incomplete
            }
            worker.execute { finish(this) { deliverOnce { onResult(result) } } }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_SECONDS = 10L
        const val PIPE_TIMEOUT_MS = 30_000L
    }
}
