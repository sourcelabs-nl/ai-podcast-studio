package com.aisummarypodcast.source

import org.springframework.http.HttpRequest
import org.springframework.http.client.ClientHttpRequestExecution
import org.springframework.http.client.ClientHttpRequestInterceptor
import org.springframework.http.client.ClientHttpResponse
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Fails a response whose body is larger than [maxBytes] while it is being read, so a server that
 * keeps sending cannot fill the heap. The limit is on the bytes read, not on the `Content-Length`
 * header, which the server chooses and may leave out.
 */
class ResponseSizeLimiter(private val maxBytes: Long) : ClientHttpRequestInterceptor {

    override fun intercept(request: HttpRequest, body: ByteArray, execution: ClientHttpRequestExecution): ClientHttpResponse =
        LimitedResponse(execution.execute(request, body), maxBytes)

    private class LimitedResponse(
        private val delegate: ClientHttpResponse,
        maxBytes: Long
    ) : ClientHttpResponse by delegate {

        private val limitedBody by lazy { LimitedInputStream(delegate.body, maxBytes) }

        override fun getBody(): InputStream = limitedBody

        /** The JDK client's response reads the rest of the body on close, which never ends for an endless one. */
        override fun close() {
            if (limitedBody.exceeded) limitedBody.close() else delegate.close()
        }
    }

    private class LimitedInputStream(source: InputStream, private val maxBytes: Long) : FilterInputStream(source) {

        private var bytesRead = 0L
        val exceeded: Boolean get() = bytesRead > maxBytes

        override fun read(): Int = super.read().also { if (it >= 0) count(1) }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, length).also { if (it > 0) count(it) }

        private fun count(bytes: Int) {
            bytesRead += bytes
            if (exceeded) throw IOException("Response is larger than the limit of $maxBytes bytes")
        }
    }
}
