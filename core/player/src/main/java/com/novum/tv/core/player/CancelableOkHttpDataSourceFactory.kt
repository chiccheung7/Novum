package com.novum.tv.core.player

import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.Call
import okhttp3.Request

/** Adds per-source cancellation to the existing protected HTTP client, without a second client. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class CancelableOkHttpDataSourceFactory(private val callFactory: Call.Factory) : HttpDataSource.Factory {
    private val defaults = HttpDataSource.RequestProperties()

    override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): CancelableOkHttpDataSourceFactory {
        defaults.clearAndSet(defaultRequestProperties)
        return this
    }

    override fun createDataSource(): HttpDataSource {
        val calls = SourceCalls(callFactory)
        val delegate = OkHttpDataSource.Factory(calls).createDataSource()
        val properties = HttpDataSource.RequestProperties()
        return object : HttpDataSource by delegate {
            override fun setRequestProperty(name: String, value: String) = properties.set(name, value)
            override fun clearRequestProperty(name: String) = properties.remove(name)
            override fun clearAllRequestProperties() = properties.clear()

            override fun open(dataSpec: DataSpec): Long {
                val generation = calls.begin()
                delegate.clearAllRequestProperties()
                defaults.snapshot.forEach(delegate::setRequestProperty)
                properties.snapshot.forEach(delegate::setRequestProperty)
                // DataSpec remains authoritative over instance and live factory defaults.
                try { return delegate.open(dataSpec) }
                catch (error: Exception) { calls.cancel(generation); throw error }
            }

            override fun close() {
                // OkHttpDataSource.close alone cannot interrupt every blocked response-body read.
                // Cancel the actual socket Call before asking the delegate to release its body.
                calls.cancel()
                delegate.close()
            }
        }
    }

    private class SourceCalls(private val upstream: Call.Factory) : Call.Factory {
        private val lock = Any()
        private var closed = true
        private var generation = 0L
        private var openingThread: Thread? = null
        private val active = mutableSetOf<Call>()

        fun begin() = synchronized(lock) {
            check(closed) { "Close the previous HTTP request before reopening it" }
            closed = false
            openingThread = Thread.currentThread()
            ++generation
        }

        override fun newCall(request: Request): Call = synchronized(lock) {
            // newCall and close can race before the request has reached OkHttp's dispatcher.
            // A cancelled Call must never be replaced with a fresh, uncancelled request.
            val call = upstream.newCall(request)
            if (closed || openingThread !== Thread.currentThread()) call.cancel()
            else active += call
            call
        }

        fun cancel(expectedGeneration: Long? = null) {
            val calls = synchronized(lock) {
                if (expectedGeneration != null && generation != expectedGeneration) return
                closed = true
                openingThread = null
                active.toList().also { active.clear() }
            }
            calls.forEach(Call::cancel)
        }
    }
}
