package com.aisummarypodcast.source

import com.aisummarypodcast.api.UnprocessableRequestException
import com.aisummarypodcast.store.ArticleRepository
import com.aisummarypodcast.store.PostRepository
import com.aisummarypodcast.store.Source
import com.aisummarypodcast.store.SourceRepository
import com.aisummarypodcast.store.SourceType
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.http.HttpTimeoutException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class SourceService(
    private val sourceRepository: SourceRepository,
    private val articleRepository: ArticleRepository,
    private val postRepository: PostRepository,
    private val rssFeedFetcher: RssFeedFetcher,
    private val websiteFetcher: WebsiteFetcher,
    private val sourceHostBreaker: SourceHostBreaker
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Deletes unprocessed articles and unlinked posts older than [maxArticleAgeDays]. Both deletes run
     * in one transaction so the cleanup is atomic.
     */
    @Transactional
    fun cleanupOldArticlesAndPosts(maxArticleAgeDays: Int) {
        val cutoff = Instant.now().minus(maxArticleAgeDays.toLong(), ChronoUnit.DAYS).toString()
        articleRepository.deleteOldUnprocessedArticles(cutoff)
        postRepository.deleteOldUnlinkedPosts(cutoff)
    }

    /**
     * The podcast's enabled sources whose polling does not cover an article window ending at
     * [windowEnd], so composing now would miss whatever they published inside it.
     *
     * A source covers the window when its last poll succeeded and happened no longer than its own
     * poll interval before [windowEnd]: that is the most recent poll the source was ever going to
     * make in time, so nothing is missing. A source that last polled before that, or whose last
     * poll failed, is behind and has content still to fetch.
     *
     * `lastPolled` is written on a failed poll too, hence the failure check: a source stuck on a
     * failing host would otherwise look freshly polled.
     */
    fun findSourcesBehindWindow(podcastId: String, windowEnd: Instant): List<Source> {
        return findEnabledByPodcastId(podcastId)
            .filter { source ->
                if (source.consecutiveFailures > 0) return@filter true
                val lastPolled = source.lastPolled?.let { runCatching { Instant.parse(it) }.getOrNull() }
                    ?: return@filter true
                val covers = windowEnd.minus(source.pollIntervalMinutes.toLong(), ChronoUnit.MINUTES)
                lastPolled.isBefore(covers)
            }
    }

    /**
     * Clears the failure state of [sources], used when a host's circuit breaker closes because a
     * poll of one of its sources succeeded.
     *
     * Without this the breaker would close while every other source on the host still sat on its
     * own accumulated backoff (up to a day), so a recovered host would trickle back over days
     * instead of resuming at its normal interval. All the writes happen together so the host
     * either recovers as a unit or not at all.
     */
    @Transactional
    fun resetFailureState(sources: List<Source>) {
        sources.filter { it.consecutiveFailures > 0 || it.lastFailureType != null }
            .forEach { source ->
                sourceRepository.save(source.copy(consecutiveFailures = 0, lastFailureType = null))
            }
    }

    fun create(podcastId: String, type: SourceType, url: String, config: SourceConfig = SourceConfig()): Source {
        validateUrl(type, url, config.categoryFilter)
        val source = Source(
            id = UUID.randomUUID().toString(),
            podcastId = podcastId,
            type = type,
            url = url,
            pollIntervalMinutes = config.pollIntervalMinutes,
            enabled = config.enabled,
            aggregate = config.aggregate,
            maxFailures = config.maxFailures,
            maxBackoffHours = config.maxBackoffHours,
            pollDelaySeconds = config.pollDelaySeconds,
            categoryFilter = config.categoryFilter,
            label = config.label,
            createdAt = Instant.now().toString()
        )
        return sourceRepository.save(source)
    }

    internal fun validateUrl(type: SourceType, url: String, categoryFilter: String? = null) {
        when (type) {
            SourceType.RSS -> validateRssUrl(url, categoryFilter)
            SourceType.WEBSITE -> validateWebsiteUrl(url)
            else -> {} // Twitter, Reddit, YouTube — skip validation
        }
    }

    private fun validateRssUrl(url: String, categoryFilter: String?) {
        try {
            // deepFetch = false: validation only needs the feed to parse and yield an item. With it
            // on, every entry's linked article is crawled on the request thread, so validating a
            // large archive (openai.com/news/rss.xml carries 1153 entries) never returns.
            val posts = rssFeedFetcher.fetch(url, "validation", null, categoryFilter, deepFetch = false)
            if (posts.isEmpty()) {
                throw UnprocessableRequestException("RSS feed at $url returned no items")
            }
        } catch (e: UnprocessableRequestException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw UnprocessableRequestException(e.message.orEmpty())
        } catch (e: Exception) {
            // The exception text stays in the log: returned to the caller, it would tell whoever adds
            // a source what an internal address answered.
            log.warn("Validation of RSS source {} failed", url, e)
            val message = when {
                e.message?.contains("Invalid XML", ignoreCase = true) == true ||
                    e.message?.contains("Content is not allowed in prolog", ignoreCase = true) == true ->
                    "URL does not appear to be a valid RSS/Atom feed"
                isUnreachable(e) -> "Could not reach URL"
                else -> "RSS feed at $url returned no content"
            }
            throw UnprocessableRequestException(message)
        }
    }

    private fun validateWebsiteUrl(url: String) {
        try {
            val post = websiteFetcher.fetch(url, "validation")
            if (post == null || post.body.isBlank()) {
                throw UnprocessableRequestException("Website at $url returned no extractable content")
            }
        } catch (e: UnprocessableRequestException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw UnprocessableRequestException(e.message.orEmpty())
        } catch (e: Exception) {
            log.warn("Validation of website source {} failed", url, e)
            throw UnprocessableRequestException("Could not fetch website at $url")
        }
    }

    /** Whether the failure is a host that does not resolve or does not answer, anywhere in the cause chain. */
    private fun isUnreachable(e: Throwable): Boolean =
        generateSequence(e) { it.cause.takeIf { cause -> cause !== it } }
            .any { it is UnknownHostException || it is ConnectException || it is SocketTimeoutException || it is HttpTimeoutException }

    /**
     * Sources of a podcast, optionally narrowed to enabled or disabled ones. Filtering happens in
     * the query rather than on the result, so the per-source article, post and breaker lookups the
     * caller performs only run for the sources it actually returns. A podcast keeps its retired
     * sources — deleting one takes its posts and articles with it, and `episode_articles` cascades —
     * so the disabled set only grows.
     */
    fun findByPodcastId(podcastId: String, enabled: Boolean? = null): List<Source> =
        if (enabled == null) sourceRepository.findByPodcastId(podcastId)
        else sourceRepository.findByPodcastIdAndEnabled(podcastId, enabled)

    fun findEnabled(): List<Source> = sourceRepository.findByEnabledTrue()

    fun findEnabledByPodcastId(podcastId: String): List<Source> = findByPodcastId(podcastId, enabled = true)

    /**
     * Persists a synthetic `lastPolled` on [source] so a restart does not make every never-polled
     * source due in the same round.
     */
    fun applyStartupJitter(source: Source, syntheticLastPolled: Instant): Source =
        sourceRepository.save(source.copy(lastPolled = syntheticLastPolled.toString()))

    fun findById(sourceId: String): Source? = sourceRepository.findByIdOrNull(sourceId)

    fun update(sourceId: String, type: SourceType, url: String, config: SourceConfig): Source? {
        val source = findById(sourceId) ?: return null
        val reEnabling = config.enabled && !source.enabled
        var updated = source.copy(type = type, url = url, pollIntervalMinutes = config.pollIntervalMinutes, enabled = config.enabled, aggregate = config.aggregate, maxFailures = config.maxFailures, maxBackoffHours = config.maxBackoffHours, pollDelaySeconds = config.pollDelaySeconds, categoryFilter = config.categoryFilter, label = config.label)
        if (reEnabling) {
            updated = updated.copy(consecutiveFailures = 0, lastFailureType = null, disabledReason = null)
        }
        return sourceRepository.save(updated)
    }

    fun getArticleCounts(sourceIds: List<String>, relevanceThreshold: Int): Map<String, SourceArticleCounts> {
        return articleRepository.getArticleCountsBySourceIds(sourceIds, relevanceThreshold)
    }

    /**
     * Host circuit breaker state for each of [sources], keyed by source id.
     *
     * The sibling count spans every enabled source sharing a host, not just those of one podcast,
     * matching the breaker itself: one breaker per host, shared by all its sources regardless of
     * which podcast points at it.
     */
    fun getHostBreakerStates(sources: List<Source>): Map<String, HostBreakerState> {
        val enabledByHost = findEnabled()
            .groupBy { extractSourceHost(it.url) }

        return sources.associate { source ->
            val host = extractSourceHost(source.url)
            val siblings = enabledByHost[host].orEmpty()
            val open = host != null && sourceHostBreaker.isOpen(host)
            source.id to HostBreakerState(host, siblings.size, open)
        }
    }

    fun getPostCounts(sourceIds: List<String>): Map<String, Int> {
        return postRepository.getPostCountsBySourceIds(sourceIds)
    }

    @Transactional
    fun delete(sourceId: String): Boolean {
        val source = findById(sourceId) ?: return false
        postRepository.deleteBySourceId(sourceId)
        articleRepository.deleteBySourceId(sourceId)
        sourceRepository.delete(source)
        log.info("Deleted source {} and its posts and articles", sourceId)
        return true
    }
}
