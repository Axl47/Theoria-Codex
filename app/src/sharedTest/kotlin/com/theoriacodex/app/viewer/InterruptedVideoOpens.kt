@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody

internal class InterruptedVideoOpens : EventListener() {
    private val client = videoHttpClient(OkHttpClient.Builder().eventListener(this).build())
    private val acquisitions = AtomicInteger()
    private val releases = AtomicInteger()
    private val closes = AtomicInteger()

    val acquired get() = acquisitions.get()
    val released get() = releases.get()
    val closed get() = closes.get()

    override fun connectionAcquired(call: Call, connection: Connection) {
        acquisitions.incrementAndGet()
    }

    override fun connectionReleased(call: Call, connection: Connection) {
        releases.incrementAndGet()
    }

    fun interrupt(url: String, publishFirst: Boolean) {
        val expected = acquired + 1
        val returned = CountDownLatch(1)
        val delivered = CountDownLatch(1)
        val source = AbandoningHttpDataSourceFactory { request ->
            val real = client.newCall(request)
            object : Call by real {
                override fun enqueue(responseCallback: Callback) {
                    val loader = Thread.currentThread()
                    real.enqueue(object : Callback by responseCallback {
                        override fun onResponse(call: Call, response: Response) {
                            if (!publishFirst) {
                                loader.interrupt()
                                check(returned.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
                            }
                            responseCallback.onResponse(call, countingClose(response))
                            delivered.countDown()
                        }
                    })
                    if (publishFirst) {
                        check(delivered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
                        loader.interrupt()
                    }
                }
            }
        }.createDataSource()
        val open = FutureTask {
            try {
                source.open(DataSpec.Builder().setUri(url).build())
                error("Interrupted load succeeded")
            } catch (failure: IOException) {
                check(failure.cause is InterruptedIOException) { failure }
            } finally {
                source.close()
                returned.countDown()
            }
        }
        thread(isDaemon = true) { open.run() }
        open.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        check(delivered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        check(acquired == expected && released == expected && closed == expected) {
            "publishFirst=$publishFirst acquired=$acquired released=$released closed=$closed"
        }
    }

    private fun countingClose(response: Response): Response {
        val body = response.body
        return response.newBuilder().body(object : ResponseBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source() = body.source()
            override fun close() {
                closes.incrementAndGet()
                body.close()
            }
        }).build()
    }

    private companion object {
        const val TIMEOUT_SECONDS = 10L
    }
}
