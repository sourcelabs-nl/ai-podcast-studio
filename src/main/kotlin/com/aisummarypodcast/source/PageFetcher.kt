package com.aisummarypodcast.source

import org.jsoup.Connection
import org.jsoup.Jsoup
import org.jsoup.UnsupportedMimeTypeException
import org.jsoup.nodes.Document
import org.springframework.stereotype.Component
import java.io.IOException
import java.net.URI

/**
 * Fetches and parses a web page whose URL a third party controls. Redirects are followed here rather
 * than by Jsoup, so [UrlGuard] checks every hop and a public page cannot redirect to an internal one.
 */
@Component
class PageFetcher(private val urlGuard: UrlGuard) {

    fun fetch(url: String, timeoutMs: Int): Document {
        var current = urlGuard.check(url)
        // Cookies set on one hop go along on later hops to the same host, as Jsoup does when it
        // follows redirects itself: consent walls and some news sites redirect until they get their
        // cookie back. They never go to another host.
        val cookiesByHost = mutableMapOf<String, MutableMap<String, String>>()
        repeat(UrlGuard.MAX_REDIRECTS + 1) {
            val response = Jsoup.connect(current.toString())
                .userAgent(USER_AGENT)
                .timeout(timeoutMs)
                .cookies(cookiesByHost[current.host.orEmpty()].orEmpty())
                .followRedirects(false)
                // Checked below instead: Jsoup would also refuse a redirect for its content type.
                .ignoreContentType(true)
                .execute()
            urlGuard.recheck(current)
            cookiesByHost.getOrPut(current.host.orEmpty()) { mutableMapOf() }.putAll(response.cookies())
            if (response.statusCode() !in 300..399) {
                requireText(response, current)
                return response.parse()
            }
            val location = response.header("Location") ?: throw IOException("Redirect without a Location header from $current")
            current = urlGuard.checkRedirect(current, location)
        }
        throw IOException("Too many redirects for $url")
    }

    /** Refuses a download such as a PDF or an image, by the same rule Jsoup applies itself. */
    private fun requireText(response: Connection.Response, uri: URI) {
        val contentType = response.contentType() ?: return
        if (!TEXT_CONTENT_TYPE.containsMatchIn(contentType)) {
            throw UnsupportedMimeTypeException("Not a text or XML page", contentType, uri.toString())
        }
    }

    companion object {
        private val TEXT_CONTENT_TYPE = Regex("^(text/|(application|\\w+)/\\w*\\+?xml)", RegexOption.IGNORE_CASE)

        const val USER_AGENT = "AiSummaryPodcast/1.0"
    }
}
