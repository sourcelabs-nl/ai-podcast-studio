package com.aisummarypodcast.research

import com.aisummarypodcast.agent.AgentWebResearch
import com.aisummarypodcast.llm.EpisodeHistoryRepository
import com.aisummarypodcast.llm.PastEpisodeMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

/**
 * The research stage that runs before compose, so compose needs no tools and completes in a single
 * model call. A tool call used to force a second compose round that re-sent and re-reasoned over the
 * whole conversation, costing minutes for lookups that took a second.
 *
 * Past coverage is looked up for every episode. Web search runs only where research is enabled (a
 * focus episode, or a podcast with deep-dive research): the research agent searches in a tool loop,
 * and the sources it found are recorded against the episode. Nothing here fails the episode: a
 * failed search contributes nothing.
 */
@Service
class PreComposeResearchService(
    private val webResearch: AgentWebResearch,
    private val episodeHistoryRepository: EpisodeHistoryRepository,
    private val researchSourceRecorder: ResearchSourceRecorder
) {

    private val log = LoggerFactory.getLogger(javaClass)

    suspend fun research(request: ResearchRequest): PreComposeResearch = withContext(Dispatchers.IO) {
        val history = lookUpHistory(request)
        if (!request.webSearchEnabled || request.subjects.isEmpty()) {
            return@withContext PreComposeResearch(history = history)
        }

        val found = webResearch.gather(request)
        request.episodeId?.let { researchSourceRecorder.replace(it, found.sources) }
        log.info(
            "[Research] Podcast '{}' ({}): {} searches, {} sources, {} past-episode matches",
            request.podcast.name, request.podcast.id, found.searchCalls, found.sources.size, history.size
        )
        PreComposeResearch(sources = found.sources, history = history, researchCalls = found.searchCalls)
    }

    private fun lookUpHistory(request: ResearchRequest): List<PastEpisodeMatch> =
        request.subjects.take(HISTORY_SUBJECT_CAP)
            .flatMap { episodeHistoryRepository.search(request.podcast.id, it, HISTORY_MATCHES_PER_SUBJECT) }
            .distinctBy { it.episodeId }
}
