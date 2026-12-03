package com.aisummarypodcast.research

/**
 * How the research stage gathers web sources for an episode. The default plans queries in one call
 * and searches them concurrently; the graph sandbox plugs in an agent that searches in a tool loop.
 * An implementation never throws for a failed search: it returns what it found. It does throw
 * `CancellationException` when its caller is cancelled.
 */
fun interface WebResearch {
    suspend fun gather(request: ResearchRequest): WebResearchResult
}

/** The sources a [WebResearch] found and the number of web searches it issued. */
data class WebResearchResult(val sources: List<BackgroundSource>, val searchCalls: Int)
