package dev.terncode.net

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/**
 * OkHttp's threads, as it makes them itself, but that a message for which there is no memory ends its socket and not the app:
 * OkHttp inflates a message before anybody sees it, and what that throws reaches nobody.
 */
internal class SocketThreads : ThreadPoolExecutor(0, Int.MAX_VALUE, IDLE_SECONDS, TimeUnit.SECONDS, SynchronousQueue(), Named) {
    private object Named : java.util.concurrent.ThreadFactory {
        private val count = AtomicInteger()

        override fun newThread(task: Runnable) = Thread(task, "tern-socket-${count.incrementAndGet()}").apply { isDaemon = true }
    }

    override fun execute(command: Runnable) = super.execute {
        try {
            command.run()
        } catch (_: OutOfMemoryError) {
            reading.get()?.invoke()
        } finally {
            reading.remove()
            CountingSockets.unwatch()
        }
    }

    companion object {
        private const val IDLE_SECONDS = 60L
        private val reading = ThreadLocal<() -> Unit>()

        /** This thread reads a socket from now on. [lost]: what to do when there is no memory for what it reads. */
        fun reads(lost: () -> Unit) = reading.set(lost)
    }
}

/**
 * Sockets that count what they receive. One that brings 32 MiB and no message is broken or means harm: OkHttp has no limit of
 * its own for a message. Bytes of the wire, so that says nothing of what is compressed (data/net/THREATS.md).
 *
 * One factory for all of an engine's connections, so that a socket can take over the connection its ticket came by: a factory
 * of its own made every socket a new connection (measured 2026-12-02: 420 to 530 ms over T3 Connect). Only a thread that reads
 * a socket counts, from [watch] on: it reads nothing else until it is given back.
 */
internal class CountingSockets : SocketFactory() {
    companion object {
        private const val MOST = 32 * 1024 * 1024
        private val counted = ThreadLocal<Count?>()

        private class Count(val heard: (Int) -> Unit) {
            var bytes = 0
        }

        /** This thread reads a socket from now on. [heard]: how many bytes came, each time some did. */
        fun watch(heard: (Int) -> Unit = {}) = counted.set(Count(heard))

        fun unwatch() = counted.remove()

        /** A message was handed over. */
        fun delivered() {
            counted.get()?.bytes = 0
        }
    }

    override fun createSocket(): Socket = Counting()

    private inner class Counting : Socket() {
        override fun getInputStream(): InputStream = Counted(super.getInputStream())
    }

    private inner class Counted(private val of: InputStream) : InputStream() {
        override fun read(): Int = of.read().also { if (it >= 0) received(1) }

        override fun read(to: ByteArray, at: Int, length: Int): Int = of.read(to, at, length).also { if (it > 0) received(it) }

        override fun available() = of.available()

        override fun close() = of.close()

        private fun received(bytes: Int) {
            val count = counted.get() ?: return
            count.bytes += bytes
            count.heard(bytes)
            if (count.bytes > MOST) throw IOException("too much without a message")
        }
    }

    // OkHttp connects by itself.

    override fun createSocket(host: String, port: Int): Socket = throw UnsupportedOperationException()

    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()

    override fun createSocket(host: InetAddress, port: Int): Socket = throw UnsupportedOperationException()

    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = throw UnsupportedOperationException()
}
