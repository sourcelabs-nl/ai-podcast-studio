package com.aisummarypodcast.source

import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import org.jsoup.UnsupportedMimeTypeException
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger

class PageFetcherTest {

    private lateinit var server: HttpServer
    private var port: Int = 0
    private val internalHits = AtomicInteger()

    @BeforeEach
    fun startServer() {
        server = HttpServer.create(InetSocketAddress(0), 0)
        port = server.address.port
        server.createContext("/start") { exchange ->
            exchange.responseHeaders.add("Location", "/internal")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/internal") { exchange ->
            internalHits.incrementAndGet()
            val bytes = "<html><body><article>internal secret</article></body></html>".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterEach
    fun stopServer() {
        server.stop(0)
    }

    @Test
    fun `follows an allowed redirect`() {
        val document = PageFetcher(testUrlGuard()).fetch("http://localhost:$port/start", 5_000)

        assertEquals("internal secret", document.select("article").text())
        assertEquals(1, internalHits.get())
    }

    @Test
    fun `follows a redirect that declares a binary content type`() {
        server.createContext("/binary-redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/internal")
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }

        val document = PageFetcher(testUrlGuard()).fetch("http://localhost:$port/binary-redirect", 5_000)

        assertEquals("internal secret", document.select("article").text())
    }

    @Test
    fun `refuses a final response that is not text`() {
        server.createContext("/file.pdf") { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/pdf")
            exchange.sendResponseHeaders(200, 4)
            exchange.responseBody.use { it.write("%PDF".toByteArray()) }
        }

        assertThrows<UnsupportedMimeTypeException> { PageFetcher(testUrlGuard()).fetch("http://localhost:$port/file.pdf", 5_000) }
    }

    @Test
    fun `carries cookies across redirect hops`() {
        var cookieSeen: String? = null
        server.createContext("/consent") { exchange ->
            exchange.responseHeaders.add("Set-Cookie", "consent=yes; Path=/")
            exchange.responseHeaders.add("Location", "/withcookie")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/withcookie") { exchange ->
            cookieSeen = exchange.requestHeaders.getFirst("Cookie")
            val bytes = "<html><body><article>ok</article></body></html>".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        PageFetcher(testUrlGuard()).fetch("http://localhost:$port/consent", 5_000)

        assertEquals("consent=yes", cookieSeen)
    }

    @Test
    fun `does not send a cookie to another host`() {
        var cookieSeen: String? = "unset"
        server.createContext("/set") { exchange ->
            exchange.responseHeaders.add("Set-Cookie", "session=secret; Path=/")
            exchange.responseHeaders.add("Location", "http://127.0.0.1:$port/other")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/other") { exchange ->
            cookieSeen = exchange.requestHeaders.getFirst("Cookie")
            val bytes = "<html><body><article>ok</article></body></html>".toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/html")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        PageFetcher(testUrlGuard()).fetch("http://localhost:$port/set", 5_000)

        assertEquals(null, cookieSeen)
    }

    @Test
    fun `stops after too many redirects`() {
        server.createContext("/loop") { exchange ->
            exchange.responseHeaders.add("Location", "/loop")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }

        val ex = assertThrows<java.io.IOException> { PageFetcher(testUrlGuard()).fetch("http://localhost:$port/loop", 5_000) }
        assertEquals("Too many redirects for http://localhost:$port/loop", ex.message)
    }

    @Test
    fun `never requests a URL on a blocked address`() {
        val fetcher = PageFetcher(testUrlGuard(allowPrivateAddresses = false))

        assertThrows<BlockedUrlException> { fetcher.fetch("http://127.0.0.1:$port/internal", 5_000) }
        assertEquals(0, internalHits.get())
    }

    @Test
    fun `discards a page whose host resolves to an internal address after the request`() {
        val guard = mockk<UrlGuard>()
        every { guard.check(any()) } answers { URI(firstArg<String>()) }
        every { guard.recheck(any()) } throws BlockedUrlException("URL points to a local or private network address")

        assertThrows<BlockedUrlException> { PageFetcher(guard).fetch("http://localhost:$port/internal", 5_000) }
    }

    @Test
    fun `does not follow a redirect the guard refuses`() {
        val guard = mockk<UrlGuard>()
        every { guard.check(any()) } answers { URI(firstArg<String>()) }
        every { guard.recheck(any()) } returns Unit
        every { guard.checkRedirect(any(), any()) } throws BlockedUrlException("URL points to a local or private network address")

        assertThrows<BlockedUrlException> { PageFetcher(guard).fetch("http://localhost:$port/start", 5_000) }
        assertEquals(0, internalHits.get())
    }
}
