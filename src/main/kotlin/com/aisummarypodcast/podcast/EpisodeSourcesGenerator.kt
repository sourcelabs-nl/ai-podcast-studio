package com.aisummarypodcast.podcast

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.Podcast
import com.aisummarypodcast.store.TopicGroupedArticle
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Component
class EpisodeSourcesGenerator(private val appProperties: AppProperties) {

    private val log = LoggerFactory.getLogger(javaClass)

    fun generate(episode: Episode, podcast: Podcast, articles: List<TopicGroupedArticle>): Path? {
        if (articles.isEmpty() && episode.recap == null) return null

        val date = DateTimeFormatter.ofPattern("yyyy-MM-dd")
            .withZone(ZoneOffset.UTC)
            .format(Instant.parse(episode.generatedAt))

        val html = buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html lang=\"en\">")
            appendLine("<head>")
            appendLine("<meta charset=\"UTF-8\">")
            appendLine("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
            appendLine("<title>${escapeHtml(podcast.name)} - $date</title>")
            appendLine("<style>")
            appendLine("body { font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif; max-width: 700px; margin: 2rem auto; padding: 0 1rem; color: #1a1a1a; line-height: 1.6; }")
            appendLine("h1 { font-size: 1.5rem; margin-bottom: 0.25rem; }")
            appendLine(".date { color: #666; font-style: italic; margin-bottom: 0.25rem; }")
            appendLine(".meta { color: #666; font-size: 0.9rem; margin-bottom: 1.5rem; }")
            appendLine(".meta a { color: #c2410c; font-weight: 600; }")
            appendLine(".summary { margin-bottom: 1.5rem; }")
            appendLine("h2 { font-size: 1.1rem; border-bottom: 1px solid #ddd; padding-bottom: 0.3rem; }")
            appendLine("h3 { font-size: 1rem; margin-top: 1.25rem; margin-bottom: 0.5rem; color: #333; }")
            appendLine("ul { padding-left: 1.25rem; }")
            appendLine("li { margin-bottom: 0.5rem; }")
            appendLine("a { color: #c2410c; }")
            appendLine("</style>")
            appendLine("</head>")
            appendLine("<body>")
            appendLine("<h1>${escapeHtml(podcast.name)}</h1>")
            appendLine("<p class=\"date\">$date</p>")

            val metaParts = buildMetaParts(episode, articles)
            if (metaParts.isNotEmpty()) {
                appendLine("<p class=\"meta\">${metaParts.joinToString(" &middot; ")}</p>")
            }

            val summary = episode.showNotes ?: episode.recap ?: scriptFallbackSummary(episode.scriptText)
            appendLine("<div class=\"summary\">")
            appendLine("<h2>Summary</h2>")
            appendLine("<p>${escapeHtml(summary)}</p>")
            appendLine("</div>")
            if (articles.isNotEmpty()) {
                val hasTopics = articles.any { it.topicOrder != null }
                if (hasTopics) {
                    // Only the topics actually discussed in the episode (topicOrder != null) are listed.
                    // Articles not discussed are intentionally omitted from the public sources page.
                    val discussed = articles.filter { it.topicOrder != null }

                    appendLine("<h2>Topics Covered</h2>")
                    var currentTopic: String? = null
                    for (article in discussed) {
                        val topicLabel = article.topic ?: "Other"
                        if (topicLabel != currentTopic) {
                            if (currentTopic != null) appendLine("</ul>")
                            appendLine("<h3>${escapeHtml(topicLabel)}</h3>")
                            appendLine("<ul>")
                            currentTopic = topicLabel
                        }
                        appendLine("<li>${articleLink(article)}</li>")
                    }
                    if (currentTopic != null) appendLine("</ul>")
                } else {
                    appendLine("<h2>Sources</h2>")
                    appendLine("<ul>")
                    for (article in articles) {
                        appendLine("<li>${articleLink(article)}</li>")
                    }
                    appendLine("</ul>")
                }
            }
            appendLine("</body>")
            appendLine("</html>")
        }

        val slug = deriveSlug(episode)
        val episodesDir = Path.of(appProperties.episodes.directory, podcast.id, "episodes")
        Files.createDirectories(episodesDir)
        val sourcesPath = episodesDir.resolve("$slug-sources.html")
        // toByteArray replaces any malformed input (e.g. a lone surrogate from corrupted source
        // data) rather than throwing, unlike Files.writeString's strict encoder. A bad character in
        // one article title must not fail the whole publish.
        Files.write(sourcesPath, html.toByteArray(Charsets.UTF_8))

        log.info("Generated sources.html for episode {} at {}", episode.id, sourcesPath)
        return sourcesPath
    }

    /**
     * Builds the metadata line shown under the date: audio length, number of sources, and a link
     * to play the episode. Parts that have no data (e.g. unknown duration, no audio file) are omitted.
     * Source count reflects the articles actually discussed when topic data is present, otherwise all
     * linked articles.
     */
    private fun buildMetaParts(episode: Episode, articles: List<TopicGroupedArticle>): List<String> {
        val parts = mutableListOf<String>()
        formatDuration(episode.durationSeconds)?.let { parts.add(escapeHtml(it)) }

        val discussedCount = articles.count { it.topicOrder != null }
        val sourceCount = if (discussedCount > 0) discussedCount else articles.size
        if (sourceCount > 0) {
            parts.add(if (sourceCount == 1) "1 source" else "$sourceCount sources")
        }

        episode.audioFilePath?.let { audioPath ->
            val audioFileName = Path.of(audioPath).fileName.toString()
            parts.add("<a href=\"${escapeHtml(audioFileName)}\">&#9654; Listen</a>")
        }
        return parts
    }

    /**
     * The article's title, linked only when its URL is http or https. An article URL comes from a
     * feed, so a `javascript:` or `data:` link would otherwise be published as a clickable link.
     */
    private fun articleLink(article: TopicGroupedArticle): String {
        val title = escapeHtml(truncateTitle(article.title))
        return if (isWebUrl(article.url)) "<a href=\"${escapeHtml(article.url.trim())}\">$title</a>" else title
    }

    private fun isWebUrl(url: String): Boolean {
        val scheme = url.trim().substringBefore(':', missingDelimiterValue = "").lowercase()
        return scheme == "http" || scheme == "https"
    }

    private fun truncateTitle(title: String): String {
        if (title.length <= 120) return title
        // take(120) counts UTF-16 code units; if the 120th unit is the high half of a surrogate
        // pair (e.g. an emoji), keeping it alone produces a lone surrogate that strict UTF-8
        // encoding rejects. Drop it so we never split a pair.
        val end = if (Character.isHighSurrogate(title[119])) 119 else 120
        return title.take(end) + "..."
    }

    private fun escapeHtml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun deriveSlug(episode: Episode): String {
        val audioPath = episode.audioFilePath
        if (audioPath != null) {
            val fileName = Path.of(audioPath).fileName.toString()
            return fileName.removeSuffix(".mp3")
        }
        val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC)
            .format(Instant.parse(episode.generatedAt))
        return "briefing-$timestamp"
    }
}
