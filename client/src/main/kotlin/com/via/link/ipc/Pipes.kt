package com.via.link.ipc

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Reads and writes pipes without ever blocking for long. Closing a pipe doesn't wake up a thread that is blocked on it,
 * so this waits in short steps and checks for cancellation and the deadline in between.
 */
object Pipes {
    class TooLargeException : IOException("Too large")

    private const val STEP_MS = 100
    private const val CHUNK = 4096 // a pipe that is ready for writing accepts at least this much at once

    /** Reads everything and closes [pipe]. */
    fun read(pipe: ParcelFileDescriptor, maxBytes: Int, timeoutMs: Long, isCancelled: () -> Boolean = { false }): ByteArray {
        pipe.use {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                await(pipe, OsConstants.POLLIN, deadline, isCancelled)
                val count = io { Os.read(pipe.fileDescriptor, buffer, 0, buffer.size) }
                if (count <= 0) return out.toByteArray()
                if (out.size() + count > maxBytes) throw TooLargeException()
                out.write(buffer, 0, count)
            }
        }
    }

    /** Writes everything and closes [pipe]. */
    fun write(pipe: ParcelFileDescriptor, bytes: ByteArray, timeoutMs: Long, isCancelled: () -> Boolean = { false }) {
        pipe.use {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            var offset = 0
            while (offset < bytes.size) {
                await(pipe, OsConstants.POLLOUT, deadline, isCancelled)
                offset += io { Os.write(pipe.fileDescriptor, bytes, offset, minOf(CHUNK, bytes.size - offset)) }
            }
        }
    }

    private fun await(pipe: ParcelFileDescriptor, event: Int, deadline: Long, isCancelled: () -> Boolean) {
        val poll = StructPollfd().apply {
            fd = pipe.fileDescriptor
            events = event.toShort()
        }
        while (true) {
            if (isCancelled()) throw IOException("Cancelled")
            if (SystemClock.elapsedRealtime() > deadline) throw IOException("Timed out")
            if (io { Os.poll(arrayOf(poll), STEP_MS) } > 0) return
        }
    }

    private fun <T> io(block: () -> T): T {
        while (true) {
            try {
                return block()
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EINTR) throw IOException(e)
            }
        }
    }
}
