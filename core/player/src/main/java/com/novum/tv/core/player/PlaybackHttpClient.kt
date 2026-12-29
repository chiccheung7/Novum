package com.novum.tv.core.player

import java.io.Closeable
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer

/** Owns the HTTP resources of one player, including its HTTP/1 fallback and subtitle requests. */
class PlaybackHttpClient(configure: OkHttpClient.Builder.() -> Unit = {}) : Closeable {
    private val closed = AtomicBoolean()
    private val lock = Any()
    private val active = mutableSetOf<Call>()

    // Always start with a private builder. Closing a player must never shut down the
    // API/image clients, or a replacement player's connections and dispatcher.
    val client: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            // A loader can submit a request after cancellation but before player.release
            // has completed. Derived clients inherit this guard as well as the pool.
            val call = chain.call()
            synchronized(lock) {
                if (closed.get()) throw InterruptedIOException("Playback HTTP session closed")
                active += call
            }
            try {
                val response = chain.proceed(chain.request())
                response.newBuilder().body(object : ResponseBody() {
                    private val body = response.body
                    private val source = object : ForwardingSource(body.source()) {
                        override fun close() {
                            try { super.close() } finally { synchronized(lock) { active -= call } }
                        }
                    }.buffer()
                    override fun contentType(): MediaType? = body.contentType()
                    override fun contentLength(): Long = body.contentLength()
                    override fun source(): BufferedSource = source
                }).build()
            } catch (error: Throwable) {
                synchronized(lock) { active -= call }
                throw error
            }
        }
        .apply(configure)
        .build()

    /** Interrupt blocked socket reads before Media3 waits for its playback thread to stop. */
    internal fun cancelRequests() {
        val calls = synchronized(lock) {
            closed.set(true)
            active.toList().also { active.clear() }
        }
        // Dispatcher no longer owns a Call once its response callback returns.
        // Track response bodies too so stalled Media3 reads are cancelled immediately.
        calls.forEach(Call::cancel)
        client.dispatcher.cancelAll()
    }

    /** Finish after Media3 closes its sources so newly idle sockets are evicted too. */
    override fun close() {
        cancelRequests()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}
