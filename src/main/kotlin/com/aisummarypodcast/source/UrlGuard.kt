package com.aisummarypodcast.source

import com.aisummarypodcast.config.AppProperties
import org.springframework.stereotype.Component
import java.net.IDN
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/** A URL the application refuses to fetch. Its message is safe to show to the user. */
class BlockedUrlException(message: String) : IllegalArgumentException(message)

/**
 * Decides whether a URL that a third party controls (a source URL, a feed entry link, a redirect
 * target) may be fetched: only `http` and `https`, and only hosts that resolve to public addresses.
 * Without this, a feed or page could make the application request its own machine, the local
 * network or a cloud metadata endpoint (SSRF).
 *
 * The HTTP client resolves the host again when it connects, so a host could answer with a public
 * address here and an internal one there (DNS rebinding). [recheck] covers that.
 */
@Component
class UrlGuard(appProperties: AppProperties) {

    private val allowPrivateAddresses = appProperties.source.allowPrivateAddresses

    fun check(url: String): URI {
        val uri = parse(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") throw BlockedUrlException("Only http and https URLs are allowed")
        val host = hostOf(uri) ?: throw BlockedUrlException("URL has no host")
        if (!allowPrivateAddresses && InetAddress.getAllByName(host).any(::isBlocked)) {
            throw BlockedUrlException("URL points to a local or private network address")
        }
        return uri
    }

    /**
     * Checks [uri] again once its response is in, before anything uses it. The JVM keeps a DNS answer
     * for 30 seconds, and both HTTP clients resolve through that cache, so this sees the address the
     * client connected to. An internal host may still receive one GET, but its answer is discarded.
     * Not covered: a connection the client kept open to an internal host and reuses once the DNS answer
     * is public again, since reuse involves no lookup.
     */
    fun recheck(uri: URI) {
        check(uri.toString())
    }

    /** Checks the target of a redirect from [from], refusing a downgrade from https to http. */
    fun checkRedirect(from: URI, location: String): URI {
        val next = try {
            resolve(from, location.trim())
        } catch (_: Exception) {
            throw BlockedUrlException("Redirect target is not valid")
        }
        if (from.scheme.equals("https", ignoreCase = true) && next.scheme.equals("http", ignoreCase = true)) {
            throw BlockedUrlException("Redirect from https to http is not allowed")
        }
        return check(next.toString())
    }

    /** Resolves [location]; `URI.resolve` drops the last path segment for a query-only one (`?page=2`). */
    private fun resolve(from: URI, location: String): URI =
        if (location.startsWith("?")) parse(from.toString().substringBefore('#').substringBefore('?') + location)
        else from.resolve(parse(location))

    /**
     * Parses leniently, as browsers and Jsoup do: feed links often carry unescaped spaces or
     * non-ASCII characters, which `java.net.URI` rejects. Those characters are percent-encoded first.
     * An international host name becomes its ASCII form (`xn--`), so the host checked is the host fetched.
     */
    private fun parse(url: String): URI {
        val trimmed = withAsciiHost(url.trim())
        return try {
            URI(trimmed)
        } catch (_: Exception) {
            try {
                URI(percentEncodeIllegal(trimmed))
            } catch (_: Exception) {
                throw BlockedUrlException("URL is not valid")
            }
        }
    }

    private fun withAsciiHost(url: String): String {
        val (scheme, authority, rest) = AUTHORITY.matchEntire(url)?.destructured ?: return url
        if (authority.all { it.code < 0x80 }) return url
        val asciiAuthority = try {
            IDN.toASCII(authority, IDN.ALLOW_UNASSIGNED)
        } catch (_: IllegalArgumentException) {
            throw BlockedUrlException("URL is not valid")
        }
        return scheme + asciiAuthority + rest
    }

    private fun percentEncodeIllegal(url: String): String = buildString {
        url.toByteArray(Charsets.UTF_8).forEach { byte ->
            val c = byte.toInt() and 0xFF
            if (c <= 0x20 || c >= 0x7F || c.toChar() in ILLEGAL_URI_CHARS) append("%%%02X".format(c)) else append(c.toChar())
        }
    }

    /** The host, also for names `java.net.URI` does not accept as a host, such as ones with an underscore. */
    private fun hostOf(uri: URI): String? =
        uri.host ?: uri.rawAuthority?.substringAfterLast('@')?.substringBefore(':')?.takeIf { it.isNotEmpty() }

    private fun isBlocked(address: InetAddress): Boolean {
        if (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress ||
            address.isAnyLocalAddress || address.isMulticastAddress
        ) return true
        val bytes = address.address
        return when (address) {
            is Inet4Address -> isBlockedIpv4(bytes)
            is Inet6Address -> isUniqueLocal(bytes) || isLocalNat64(bytes) ||
                embeddedIpv4(address)?.let(::isBlocked) == true
            else -> false
        }
    }

    private fun isBlockedIpv4(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xFF
        val second = bytes[1].toInt() and 0xFF
        val thisNetwork = first == 0
        val carrierGradeNat = first == 100 && second in 64..127
        val protocolAssignments = first == 192 && second == 0 && bytes[2].toInt() == 0
        val benchmarking = first == 198 && second in 18..19
        val reservedOrBroadcast = first >= 240
        return thisNetwork || carrierGradeNat || protocolAssignments || benchmarking || reservedOrBroadcast
    }

    /**
     * The IPv4 address an IPv6 address leads to: IPv4-compatible (`::/96`), NAT64 (`64:ff9b::/96`)
     * or 6to4 (`2002::/16`). A gateway translates these, so the IPv4 rules apply to them too.
     */
    private fun embeddedIpv4(address: Inet6Address): InetAddress? {
        val bytes = address.address
        val start = when {
            address.isIPv4CompatibleAddress || bytes.startsWith(NAT64_PREFIX) -> 12
            bytes.startsWith(SIX_TO_FOUR_PREFIX) -> 2
            else -> return null
        }
        return InetAddress.getByAddress(bytes.copyOfRange(start, start + 4))
    }

    /** `64:ff9b:1::/48`, NAT64 for use inside one network. */
    private fun isLocalNat64(bytes: ByteArray): Boolean = bytes.startsWith(LOCAL_NAT64_PREFIX)

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean = copyOf(prefix.size).contentEquals(prefix)

    private fun isUniqueLocal(bytes: ByteArray): Boolean = (bytes[0].toInt() and 0xFE) == 0xFC

    companion object {
        /** Most redirects a fetch follows before giving up. */
        const val MAX_REDIRECTS = 5

        private val NAT64_PREFIX = byteArrayOf(0, 0x64, 0xFF.toByte(), 0x9B.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
        private val LOCAL_NAT64_PREFIX = byteArrayOf(0, 0x64, 0xFF.toByte(), 0x9B.toByte(), 0, 1)
        private val SIX_TO_FOUR_PREFIX = byteArrayOf(0x20, 0x02)

        /** Scheme, authority and the rest of an absolute URL. */
        private val AUTHORITY = Regex("([A-Za-z][A-Za-z0-9+.-]*://)([^/?#]*)(.*)", RegexOption.DOT_MATCHES_ALL)

        private const val ILLEGAL_URI_CHARS = "\"<>\\^`{|}"
    }
}
