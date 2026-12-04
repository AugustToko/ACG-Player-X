package top.geek_studio.chenlongcould.musicplayer.sources

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

/** Bounded transport with no cookie jar, credentials, insecure redirects or response-body logging. */
internal class SourceHttpClient {
    suspend fun getJson(url: URI): JSONObject = withContext(Dispatchers.IO) {
        val connection = AtomicReference<HttpURLConnection?>()
        coroutineScope {
            val request = async {
                val text = readText(url, connection, coroutineContext)
                coroutineContext.ensureActive()
                try {
                    checkSourceJsonDepth(text)
                    val tokener = JSONTokener(text)
                    val document = tokener.nextValue()
                    if (document !is JSONObject || tokener.nextClean() != '\u0000') {
                        throw SourceException(SourceErrorKind.PROTOCOL, "音乐源返回的内容不是 JSON 对象")
                    }
                    document
                } catch (exception: SourceException) {
                    throw exception
                } catch (exception: StackOverflowError) {
                    // A platform parser may accept syntax differently from the preflight. Keep
                    // that narrow recursive-parser failure from crashing the playback process.
                    throw SourceException(SourceErrorKind.PROTOCOL, "音乐源 JSON 嵌套过深", exception)
                } catch (exception: Exception) {
                    throw SourceException(SourceErrorKind.PROTOCOL, "音乐源返回了无法解析的 JSON", exception)
                }
            }
            // await is cancellable even when the worker is in a blocking socket read. Disconnect
            // before coroutineScope waits for that child, so a new query does not retain old I/O.
            try {
                request.await()
            } finally {
                connection.getAndSet(null)?.disconnect()
            }
        }
    }

    private fun readText(
        initialUrl: URI,
        activeConnection: AtomicReference<HttpURLConnection?>,
        context: CoroutineContext,
    ): String {
        var url = requireHttpsUri(initialUrl.toASCIIString())
        val deadline = System.nanoTime() + REQUEST_DEADLINE_NS
        try {
            repeat(MAX_REDIRECTS + 1) { hop ->
                checkActive(context, deadline)
                val connection = url.toURL().openConnection() as HttpURLConnection
                activeConnection.set(connection)
                try {
                    checkActive(context, deadline)
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = TIMEOUT_MS
                    connection.readTimeout = TIMEOUT_MS
                    connection.useCaches = false
                    connection.setRequestProperty("Accept", "application/json")
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    connection.setRequestProperty("User-Agent", "ACG-Player-X/2")
                    val status = connection.responseCode
                    checkActive(context, deadline)
                    if (status in REDIRECT_CODES) {
                        if (hop == MAX_REDIRECTS) {
                            throw SourceException(SourceErrorKind.HTTP, "音乐源重定向次数过多")
                        }
                        val location = connection.getHeaderField("Location")
                            ?: throw SourceException(SourceErrorKind.HTTP, "音乐源返回了无效的重定向")
                        val target = runCatching { url.resolve(location) }.getOrNull()
                            ?: throw SourceException(SourceErrorKind.HTTP, "音乐源返回了无效的重定向")
                        url = requireHttpsUri(target.toASCIIString())
                        return@repeat
                    }
                    if (status !in 200..299) {
                        val message = when (status) {
                            401, 403 -> "音乐源拒绝访问，请检查服务端权限"
                            404 -> "音乐源接口不存在，请检查地址和类型"
                            429 -> "音乐源请求过于频繁，请稍后重试"
                            else -> "音乐源请求失败（HTTP $status）"
                        }
                        throw SourceException(SourceErrorKind.HTTP, message)
                    }
                    if (connection.contentType?.substringBefore(';')?.trim().equals("text/html", true)) {
                        throw SourceException(SourceErrorKind.PROTOCOL, "该地址返回网页，请填写 JSON 目录或 API 地址")
                    }
                    if ((connection.getHeaderField("Content-Length")?.toLongOrNull() ?: 0) > MAX_RESPONSE_BYTES) {
                        throw tooLarge()
                    }
                    val output = ByteArrayOutputStream(8_192)
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(8_192)
                        while (true) {
                            checkActive(context, deadline)
                            val count = input.read(buffer)
                            if (count == -1) break
                            if (output.size() + count > MAX_RESPONSE_BYTES) throw tooLarge()
                            output.write(buffer, 0, count)
                        }
                    }
                    checkActive(context, deadline)
                    return try {
                        Charsets.UTF_8.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(output.toByteArray()))
                            .toString().removePrefix("\uFEFF")
                    } catch (exception: Exception) {
                        throw SourceException(SourceErrorKind.PROTOCOL, "音乐源需要返回 UTF-8 JSON", exception)
                    }
                } finally {
                    activeConnection.compareAndSet(connection, null)
                    connection.disconnect()
                }
            }
            throw SourceException(SourceErrorKind.HTTP, "音乐源重定向次数过多")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (exception: SourceException) {
            throw exception
        } catch (exception: SocketTimeoutException) {
            context.ensureActive()
            throw SourceException(SourceErrorKind.TIMEOUT, "音乐源连接超时，请稍后重试", exception)
        } catch (exception: IOException) {
            context.ensureActive()
            throw SourceException(SourceErrorKind.NETWORK, "无法连接音乐源，请检查网络和 HTTPS 证书", exception)
        } catch (exception: RuntimeException) {
            // Some URLConnection implementations throw an internal IllegalStateException/NPE
            // when disconnect races a blocking read. Cancellation must remain cancellation.
            context.ensureActive()
            throw SourceException(SourceErrorKind.NETWORK, "音乐源连接中断，请重试", exception)
        }
    }

    private fun checkActive(context: CoroutineContext, deadline: Long) {
        context.ensureActive()
        if (System.nanoTime() >= deadline) throw SocketTimeoutException("Source request deadline")
    }

    private fun tooLarge() = SourceException(SourceErrorKind.RESPONSE_TOO_LARGE, "音乐源响应超过 2 MiB 上限")

    private companion object {
        const val MAX_RESPONSE_BYTES = 2 * 1_024 * 1_024
        const val TIMEOUT_MS = 8_000
        const val REQUEST_DEADLINE_NS = 20_000_000_000L
        const val MAX_REDIRECTS = 3
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
