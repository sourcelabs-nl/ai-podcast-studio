package com.aisummarypodcast.agent

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.llm.RunOverrides
import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.podcast.EpisodeWindow
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.EpisodePurpose
import com.aisummarypodcast.store.EpisodeStatus
import com.aisummarypodcast.store.Podcast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.ai.agent.AgentRunResult
import org.springframework.ai.agent.InteractionRequiredException
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.RunIdentification
import org.springframework.ai.agent.graph.GraphAgent
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

/**
 * Runs an episode through the Spring AI Agent graph built by [EpisodeGraphAgentFactory], as a
 * sandbox experiment next to [com.aisummarypodcast.podcast.PipelineRunner]: the episode is never
 * sent to TTS or published, its articles stay unconsumed and the schedule does not move.
 *
 * A run is identified by its episode, so a failed run can be resumed after a restart without
 * storing the run id anywhere else. The run configuration and window are read back from the
 * episode on resume.
 */
@Service
class EpisodeGraphRunner(
    private val agentFactory: EpisodeGraphAgentFactory,
    private val episodeService: EpisodeService,
    private val appProperties: AppProperties,
    private val jsonMapper: JsonMapper
) {

    private val log = LoggerFactory.getLogger(javaClass)

    suspend fun start(podcast: Podcast, window: EpisodeWindow, overrides: RunOverrides? = null): GraphRunResult {
        val config = RunConfig.resolve(appProperties, podcast, overrides)
        val episode = episodeService.createGeneratingEpisode(podcast, window, updateLastGenerated = false)
        episodeService.recordRun(episode.id!!, EpisodePurpose.EXPERIMENT, jsonMapper.writeValueAsString(config))
        val context = EpisodeGraphContext(podcast, episode.id, window, config)
        return execute(context, episode) { it.result(GraphRunInput(episode.id), runIdentificationOf(episode.id)) }
    }

    /** Resumes a failed graph run after its last completed stage. */
    suspend fun resume(podcast: Podcast, episodeId: Long): GraphRunResult {
        val episode = episodeService.findById(episodeId)
            ?: throw IllegalArgumentException("Episode $episodeId does not exist")
        require(episode.status == EpisodeStatus.FAILED) { "Only a failed graph run resumes, episode $episodeId is ${episode.status}" }
        val context = EpisodeGraphContext(podcast, episodeId, windowOf(episode), runConfigOf(episode))
        return execute(context, episodeService.resetForRetry(episode)) {
            it.result(GraphRunInput(episodeId), runIdentificationOf(episodeId))
        }
    }

    /** Resumes a run paused for review with the reviewer's decision. Nothing before the pause runs again. */
    suspend fun review(podcast: Podcast, episodeId: Long, approved: Boolean): GraphRunResult {
        val episode = episodeService.findById(episodeId)
            ?: throw IllegalArgumentException("Episode $episodeId does not exist")
        require(episode.status == EpisodeStatus.PENDING_REVIEW) { "Episode $episodeId is ${episode.status}, not awaiting review" }
        val context = EpisodeGraphContext(podcast, episodeId, windowOf(episode), runConfigOf(episode))
        return execute(context, episode) { it.resumeResult(runIdentificationOf(episodeId), ReviewDecision(approved)) }
    }

    private suspend fun execute(
        context: EpisodeGraphContext,
        episode: Episode,
        call: (GraphAgent<GraphRunInput, GraphRunOutput>) -> AgentRunResult<GraphRunOutput>
    ): GraphRunResult =
        try {
            val output = withContext(Dispatchers.IO) { call(agentFactory.build(context)).output() }
            GraphRunResult.Finished(output)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InteractionRequiredException) {
            log.info("[Graph] Run for episode {} paused for review", context.episodeId)
            episodeService.markGraphSandboxAwaitingReview(context.episodeId)
            GraphRunResult.AwaitingReview(context.episodeId)
        } catch (e: RunException) {
            // A cancelled stage reaches us wrapped. The run did not fail: it keeps its episode as
            // generating and its checkpoint, so it can still resume.
            (e.cause as? CancellationException)?.let { throw it }
            val cause = e.cause ?: e
            log.error("[Graph] Run failed for episode {} (podcast '{}' ({})): {}",
                context.episodeId, context.podcast.name, context.podcast.id, cause.message, cause)
            episodeService.failEpisode(context.podcast, cause.message ?: "Unknown error", episode)
            GraphRunResult.Failed(context.episodeId, cause.message)
        }

    private fun windowOf(episode: Episode): EpisodeWindow {
        val start = episode.windowStart ?: throw IllegalStateException("Episode ${episode.id} has no window")
        val end = episode.windowEnd ?: throw IllegalStateException("Episode ${episode.id} has no window")
        return EpisodeWindow(Instant.parse(start), Instant.parse(end))
    }

    private fun runConfigOf(episode: Episode): RunConfig {
        val json = episode.runConfigJson ?: throw IllegalStateException("Episode ${episode.id} has no recorded run configuration")
        return jsonMapper.readValue(json, RunConfig::class.java)
    }

    companion object {
        /** One run per episode, so the episode id is enough to find a run's checkpoint again. */
        fun runIdentificationOf(episodeId: Long) = RunIdentification("episode-graph", "episode-$episodeId")
    }
}
