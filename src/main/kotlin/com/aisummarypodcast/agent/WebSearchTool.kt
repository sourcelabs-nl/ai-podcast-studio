package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.UntrustedContent
import com.aisummarypodcast.research.BackgroundSource
import com.aisummarypodcast.research.RESULTS_PER_QUERY
import com.aisummarypodcast.research.ResearchService
import com.aisummarypodcast.research.TavilyResult
import com.aisummarypodcast.source.PostSanitizer
import com.aisummarypodcast.util.UntrustedText
import org.slf4j.LoggerFactory
import org.springframework.ai.tool.annotation.Tool
import org.springframework.ai.tool.annotation.ToolParam
import java.util.Collections
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.atomic.AtomicInteger

/**
 * The web search tool of one research agent run. It collects every source it returns, because the
 * agent's final answer is prose and the sources are what compose needs. It enforces [queryCap]
 * itself: past the budget it searches nothing and tells the model to stop.
 *
 * [isCancelled] tells whether the run's caller was cancelled. An HTTP client can clear the thread's
 * interrupt flag, after which the loop would go on calling the model; a cancelled search sets the
 * flag again, so the loop's next blocking call is interrupted.
 */
class WebSearchTool(
    private val researchService: ResearchService,
    private val userId: String,
    private val queryCap: Int,
    private val isCancelled: () -> Boolean = { false }
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val calls = AtomicInteger()
    private val found = Collections.synchronizedList(mutableListOf<BackgroundSource>())

    val sources: List<BackgroundSource> get() = synchronized(found) { found.distinctBy { it.url } }
    val searchCalls: Int get() = minOf(calls.get(), queryCap)

    @Tool(description = "Search the web. Returns titles, URLs and snippets of the best matching pages.")
    fun search(@ToolParam(description = "A short, specific web search query") query: String): String {
        stopIfCancelled()
        // The model chose this query after reading text derived from untrusted articles, so it is
        // bounded here, outside the model, before it leaves the application.
        val boundedQuery = UntrustedText.singleLine(query, MAX_QUERY_CHARS)
        if (calls.incrementAndGet() > queryCap) return "Search budget used up. Do not search again; answer now."
        if (boundedQuery.isEmpty()) return "Empty query. Search with a specific query."
        val results = try {
            researchService.search(userId, boundedQuery, RESULTS_PER_QUERY).results.mapNotNull(::sanitized)
        } catch (e: Exception) {
            stopIfCancelled()
            if (Thread.currentThread().isInterrupted || e.causedByInterrupt()) throw e
            log.warn("[Research] Agent web search failed for query '{}': {}", boundedQuery, e.message)
            return "The search failed. Try another query or answer with what you have."
        }
        found += results.map { BackgroundSource(query = boundedQuery, title = it.title, url = it.url, snippet = it.content) }
        if (results.isEmpty()) return "No results."
        return results.joinToString("\n\n") {
            UntrustedContent.delimit("${it.title}\n${it.url}\n${it.content.take(SNIPPET_CHARS)}")
        }
    }

    private fun stopIfCancelled() {
        if (!isCancelled()) return
        Thread.currentThread().interrupt()
        throw CancellationException("Research cancelled")
    }

    /**
     * Search results are text third parties wrote, and they reach this agent and the compose prompt.
     * Cleaned here rather than on fetch, so results served from the search cache are covered too.
     * Null for a result without a usable title or URL.
     */
    private fun sanitized(result: TavilyResult): TavilyResult? {
        val title = UntrustedText.singleLine(result.title, PostSanitizer.MAX_TITLE_CHARS)
        val url = UntrustedText.url(result.url)
        if (title.isEmpty() || url.isEmpty() || url.length > UntrustedText.MAX_URL_CHARS) return null
        return TavilyResult(title, url, UntrustedText.clean(result.content, MAX_SNIPPET_CHARS))
    }

    companion object {
        /** Longest query sent to the search provider. */
        const val MAX_QUERY_CHARS = 300

        /** Longest snippet kept per search result, and so passed to the compose prompt. */
        const val MAX_SNIPPET_CHARS = 5_000

        /** The model only needs enough to judge coverage and pick the next query; compose gets the full snippet. */
        private const val SNIPPET_CHARS = 400
    }
}
