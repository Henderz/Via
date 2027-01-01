package com.via.link

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.via.link.client.Reason
import com.via.link.ipc.ChatCodec
import com.via.link.ipc.ILlmService
import com.via.link.ipc.IViaCallback
import com.via.link.ipc.Pipes
import com.via.link.ipc.Protocol
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

internal class LlmService(
    private val gate: CallerGate,
    private val backend: LlmBackend,
    private val config: () -> LlmConfig?,
    private val onUse: (uid: Int) -> Unit,
) : ILlmService.Stub() {

    /** The UID is part of it, so an app can only cancel its own calls. */
    private data class Key(val uid: Int, val callId: String)

    private val threads = Executors.newCachedThreadPool()
    private val running = ConcurrentHashMap<Key, Cancellation>()
    private val statusSlots = Semaphore(4)
    private val chatSlots = Semaphore(2)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        gate.enforce()
        return super.onTransact(code, data, reply, flags)
    }

    override fun getVersion() = Protocol.LLM_VERSION

    override fun status(callId: String, callback: IViaCallback) {
        run(callId, callback, statusSlots) { cancellation ->
            val config = config() ?: throw BackendException(Reason.NOT_CONFIGURED)
            when (backend.health(config, cancellation)) {
                Health.READY -> callback.onStatus(Protocol.STATUS_READY, 0)
                Health.LOADING -> callback.onStatus(Protocol.STATUS_LOADING, 0)
            }
        }
    }

    override fun chat(callId: String, request: ParcelFileDescriptor, callback: IViaCallback) {
        val uid = Binder.getCallingUid()
        val accepted = run(callId, callback, chatSlots) { cancellation ->
            val reply = request.use {
                val config = config() ?: throw BackendException(Reason.NOT_CONFIGURED)
                val decoded = try {
                    ChatCodec.decodeRequest(Pipes.read(it, Protocol.MAX_REQUEST_BYTES, PIPE_TIMEOUT_MS) { cancellation.isCancelled })
                } catch (_: ChatCodec.InvalidException) {
                    throw BackendException(Reason.INVALID_REQUEST)
                } catch (_: Pipes.TooLargeException) {
                    throw BackendException(Reason.TOO_LARGE)
                }
                onUse(uid)
                backend.chat(config, decoded, cancellation)
            }
            val bytes = ChatCodec.encodeReply(reply.text, reply.truncated)
            if (bytes.size > Protocol.MAX_REPLY_BYTES) throw BackendException(Reason.TOO_LARGE)
            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
            writeEnd.use {
                readEnd.use { callback.onReply(it) }
                Pipes.write(it, bytes, PIPE_TIMEOUT_MS) { cancellation.isCancelled }
            }
        }
        if (!accepted) request.close()
    }

    override fun cancel(callId: String) {
        running[Key(Binder.getCallingUid(), callId)]?.cancel()
    }

    fun cancelAll() = running.values.forEach { it.cancel() }

    /** Returns false if the call was refused, in which case [work] never runs. */
    private fun run(callId: String, callback: IViaCallback, slots: Semaphore, work: (Cancellation) -> Unit): Boolean {
        val key = Key(Binder.getCallingUid(), callId)
        val cancellation = Cancellation()
        if (!slots.tryAcquire()) {
            reportFailure(callback, Reason.BUSY)
            return false
        }
        if (running.putIfAbsent(key, cancellation) != null) {
            slots.release()
            reportFailure(callback, Reason.INVALID_REQUEST)
            return false
        }
        val onDeath = IBinder.DeathRecipient { cancellation.cancel() }
        try {
            callback.asBinder().linkToDeath(onDeath, 0)
        } catch (_: RemoteException) { // already dead
            running.remove(key)
            slots.release()
            return false
        }
        threads.execute {
            try {
                work(cancellation)
            } catch (e: BackendException) {
                reportFailure(callback, e.reason)
            } catch (_: CancelledException) {
                // the client already knows
            } catch (_: RemoteException) {
                // the client is gone
            } catch (_: IOException) {
                // the client stopped reading or writing
                reportFailure(callback, Reason.INVALID_REQUEST)
            } finally {
                callback.asBinder().unlinkToDeath(onDeath, 0)
                running.remove(key)
                slots.release()
            }
        }
        return true
    }

    private fun reportFailure(callback: IViaCallback, reason: Reason) {
        try {
            callback.onFailed(reason.code)
        } catch (_: RemoteException) {
            // the client is gone
        }
    }

    private companion object {
        const val PIPE_TIMEOUT_MS = 30_000L
    }
}
