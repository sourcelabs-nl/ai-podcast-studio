package com.aisummarypodcast.source

import com.aisummarypodcast.store.Post
import com.aisummarypodcast.util.UntrustedText

/**
 * Cleans every field of a fetched post with [UntrustedText] before it is stored. Returns null for a
 * post that cannot be stored safely: an empty title or URL after cleaning, or a URL too long to keep
 * whole (cutting it would store and publish a different URL).
 */
object PostSanitizer {

    const val MAX_TITLE_CHARS = 300
    const val MAX_AUTHOR_CHARS = 200

    fun sanitize(post: Post, maxBodyChars: Int): Post? {
        val title = UntrustedText.singleLine(post.title, MAX_TITLE_CHARS)
        val url = UntrustedText.url(post.url)
        if (title.isEmpty() || url.isEmpty() || url.length > UntrustedText.MAX_URL_CHARS) return null
        return post.copy(
            title = title,
            body = UntrustedText.clean(post.body, maxBodyChars),
            url = url,
            author = post.author?.let { UntrustedText.singleLine(it, MAX_AUTHOR_CHARS) }?.takeIf { it.isNotEmpty() }
        )
    }
}
