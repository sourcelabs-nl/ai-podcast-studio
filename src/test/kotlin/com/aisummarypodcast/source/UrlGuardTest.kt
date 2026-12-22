package com.aisummarypodcast.source

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.net.URI

class UrlGuardTest {

    private val guard = testUrlGuard(allowPrivateAddresses = false)

    @ParameterizedTest
    @ValueSource(
        strings = [
            "http://127.0.0.1/feed",
            "http://127.1.2.3/",
            "http://10.0.0.1/",
            "http://172.16.0.1/",
            "http://192.168.1.1/",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.0.1/",
            "http://0.0.0.0/",
            "http://224.0.0.1/",
            "http://[::1]/",
            "http://[::]/",
            "http://[fe80::1]/",
            "http://[fc00::1]/",
            "http://[fd12:3456::1]/",
            "http://[::ffff:127.0.0.1]/",
            "http://[::ffff:169.254.169.254]/",
            "http://localhost:8085/admin/backup",
            "http://[64:ff9b::127.0.0.1]/",
            "http://[64:ff9b::a9fe:a9fe]/",
            "http://[64:ff9b:1::1]/",
            "http://[2002:7f00:1::]/",
            "http://[2002:c0a8:101::]/",
            "http://192.0.0.192/",
            "http://198.18.0.1/",
            "http://240.0.0.1/",
            "http://255.255.255.255/",
        ]
    )
    fun `refuses local, private and link-local addresses`(url: String) {
        val ex = assertThrows<BlockedUrlException> { guard.check(url) }
        assertEquals("URL points to a local or private network address", ex.message)
    }

    @ParameterizedTest
    @ValueSource(strings = ["file:///etc/passwd", "ftp://93.184.215.14/x", "jar:file:/x.jar!/", "javascript:alert(1)", "gopher://93.184.215.14/"])
    fun `refuses schemes other than http and https`(url: String) {
        val ex = assertThrows<BlockedUrlException> { guard.check(url) }
        assertEquals("Only http and https URLs are allowed", ex.message)
    }

    @ParameterizedTest
    @ValueSource(strings = ["http://[64:ff9b::5db8:d70e]/", "http://[2002:5db8:d70e::1]/", "http://198.20.0.1/", "http://192.0.1.1/"])
    fun `accepts public addresses next to or translated through a special range`(url: String) {
        assertEquals(URI(url), guard.check(url))
    }

    @Test
    fun `accepts a public address`() {
        assertEquals(URI("https://93.184.215.14/feed"), guard.check("https://93.184.215.14/feed"))
    }

    @Test
    fun `allows private addresses when configured`() {
        val permissive = testUrlGuard(allowPrivateAddresses = true)
        assertEquals(URI("http://127.0.0.1/feed"), permissive.check("http://127.0.0.1/feed"))
    }

    @Test
    fun `accepts a link with an unescaped space or non-ASCII character`() {
        assertEquals("/a%20b/caf%C3%A9", guard.check("https://93.184.215.14/a b/café").rawPath)
    }

    @Test
    fun `reads a host name that java URI does not accept`() {
        val permissive = testUrlGuard(allowPrivateAddresses = true)
        assertEquals("my_host.example", permissive.check("https://my_host.example/feed").rawAuthority)
    }

    @Test
    fun `refuses a redirect to a private address`() {
        assertThrows<BlockedUrlException> {
            guard.checkRedirect(URI("https://93.184.215.14/feed"), "http://10.0.0.1/feed")
        }
    }

    @Test
    fun `refuses a redirect from https to http`() {
        val ex = assertThrows<BlockedUrlException> {
            guard.checkRedirect(URI("https://93.184.215.14/feed"), "http://93.184.215.14/feed")
        }
        assertEquals("Redirect from https to http is not allowed", ex.message)
    }

    @Test
    fun `resolves a query-only redirect against the full path`() {
        assertEquals(
            URI("https://93.184.215.14/a/page?consent=1"),
            guard.checkRedirect(URI("https://93.184.215.14/a/page?old=1"), "?consent=1")
        )
    }

    @Test
    fun `an international host becomes ASCII, also when the path needs encoding`() {
        val permissive = testUrlGuard(allowPrivateAddresses = true)
        assertEquals(URI("https://xn--bcher-kva.de/a%20b"), permissive.check("https://bücher.de/a b"))
    }

    @Test
    fun `refuses a loopback address written in fullwidth digits`() {
        assertThrows<BlockedUrlException> { guard.check("http://１２７.0.0.1/") }
    }

    @Test
    fun `resolves a relative redirect against the current URL`() {
        assertEquals(
            URI("https://93.184.215.14/new/feed"),
            guard.checkRedirect(URI("https://93.184.215.14/old/feed"), "/new/feed")
        )
    }
}
