package jp.nuits.echomuse.service

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Reads short texts from the fixed services that the standby screen uses. */
internal object WebText {
    class Reply(val status: Int, val body: String)

    private const val MAX_BYTES = 512 * 1024

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    suspend fun get(url: HttpUrl) = get(url, MAX_BYTES)

    suspend fun get(url: HttpUrl, maxBytes: Int): Reply = suspendCancellableCoroutine { waiting ->
        val call = client.newCall(Request.Builder().url(url).header("User-Agent", "EchoMuse").build())
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val reply = try {
                    response.use {
                        val (body, cut) = WebPictures.readUpTo(it.body?.byteStream() ?: ByteArray(0).inputStream(), maxBytes)
                        if (cut) throw IOException("The reply is too long")
                        Reply(it.code, body.decodeToString())
                    }
                } catch (e: IOException) {
                    return waiting.resumeWithException(e)
                }
                waiting.resume(reply)
            }
        })
    }
}
