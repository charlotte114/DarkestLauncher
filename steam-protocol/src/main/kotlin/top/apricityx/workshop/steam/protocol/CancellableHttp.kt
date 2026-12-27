package top.apricityx.workshop.steam.protocol

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/** A forwarding interceptor may start a separate OkHttp call outside the original exchange. */
private class ForwardedCall {
    @Volatile var current: Call? = null
}

fun Call.executeForwarded(parent: Call): Response {
    parent.request().tag(ForwardedCall::class.java)?.current = this
    // Register first so cancellation cannot race between this check and execute().
    if (parent.isCanceled()) throw IOException("Canceled")
    return execute()
}

/** Keep cancellation attached until the response body has also been read and closed. */
suspend fun <T> OkHttpClient.readCancellable(request: Request, read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val forwarded = ForwardedCall()
        val call = newCall(request.newBuilder().tag(ForwardedCall::class.java, forwarded).build())
        continuation.invokeOnCancellation {
            call.cancel()
            forwarded.current?.cancel()
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching { response.use(read) })
            }
        })
    }
