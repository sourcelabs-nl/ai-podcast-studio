package com.aisummarypodcast.agent

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.llm.RunOverrides
import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.podcast.EpisodeStatusNotAllowedException
import com.aisummarypodcast.podcast.EpisodeWindow
import com.aisummarypodcast.podcast.EpisodeWindowResolver
import com.aisummarypodcast.podcast.ExperimentRunIdentity
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.EpisodePurpose
import com.aisummarypodcast.store.EpisodeStatus
import com.aisummarypodcast.store.Podcast
import jakarta.annotation.PreDestroy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import org.springframework.ai.agent.InteractionRequiredException
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.RunIdentification
import org.springframework.ai.agent.checkpoint.CheckpointStore
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs an episode through the Spring AI Agent graph built by [EpisodeGraphAgentFactory], as a
 * sandbox experiment next to [com.aisummarypodcast.podcast.PipelineRunner]: the episode is never
 * sent to TTS or published, its articles stay unconsumed and the schedule does not move. The graph
 * is reachable only this way, so a graph run is a sandbox run by construction.
 *
 * A run is identified by its episode, so a failed run can be resumed after a restart without
 * storing the run id anywhere else. The run configuration and window are read back from the
 * episode on resume. Only an experiment episode that still has a checkpoint is resumed or reviewed
 * here, so a regular episode never ends up in the graph.
 *
 * Every entry point validates first and throws [EpisodeStatusNotAllowedException] for an episode
 * in the wrong state; the `InBackground` variants then run the graph in [graphScope] and return at
 * once.
 */
@Service
class EpisodeGraphRunner(
    private val agentFactory: EpisodeGraphAgentFactory,
    private val episodeService: EpisodeService,
    private val episodeWindowResolver: EpisodeWindowResolver,
    private val checkpointStore: CheckpointStore,
    private val appProperties: AppProperties,
    private val jsonMapper: JsonMapper
) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val graphScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /** Episodes with a run in flight, so two requests cannot run the same checkpoint at once. */
    private val inFlight: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    @PreDestroy
    fun shutdown() = graphScope.cancel()

    /** Starts a graph run on the podcast's current window. */
    fun startInBackground(podcast: Podcast, overrides: RunOverrides? = null): Episode =
        prepareStart(podcast, episodeWindowResolver.resolveForNow(podcast), overrides).also(::launch).episode

    /**
     * Starts a graph run that recomposes [source]'s article set, as a regular experiment run does,
     * so the two compare on the same articles. Its episode is an experiment episode of [source],
     * listed by the experiments endpoint. Like an experiment run it bypasses the LLM cache unless
     * [overrides] says otherwise.
     */
    fun startFromEpisodeInBackground(podcast: Podcast, source: Episode, overrides: RunOverrides? = null): Episode =
        prepareFromEpisode(podcast, source, overrides).also(::launch).episode

    fun resumeInBackground(podcast: Podcast, episode: Episode): Episode =
        prepareResume(podcast, episode).also(::launch).episode

    fun reviewInBackground(podcast: Podcast, episode: Episode, approved: Boolean): Episode =
        prepareReview(podcast, episode, approved).also(::launch).episode

    suspend fun start(podcast: Podcast, window: EpisodeWindow, overrides: RunOverrides? = null): GraphRunResult =
        execute(prepareStart(podcast, window, overrides))

    /** Resumes a failed graph run after its last completed stage. */
    suspend fun resume(podcast: Podcast, episode: Episode): GraphRunResult = execute(prepareResume(podcast, episode))

    /** Resumes a run paused for review with the reviewer's decision. Nothing before the pause runs again. */
    suspend fun review(podcast: Podcast, episode: Episode, approved: Boolean): GraphRunResult =
        execute(prepareReview(podcast, episode, approved))

    private fun prepareStart(podcast: Podcast, window: EpisodeWindow, overrides: RunOverrides?): PreparedGraphRun {
        val config = RunConfig.resolve(appProperties, podcast, overrides)
        val episode = episodeService.createGeneratingEpisode(podcast, window, updateLastGenerated = false)
        return prepareNew(EpisodeGraphContext(podcast, episode.id!!, window, config), episode)
    }

    private fun prepareFromEpisode(podcast: Podcast, source: Episode, overrides: RunOverrides?): PreparedGraphRun {
        val sourceId = source.id!!
        if (source.purpose == EpisodePurpose.EXPERIMENT) {
            throw EpisodeStatusNotAllowedException("Episode $sourceId is itself an experiment episode; run on its source instead")
        }
        if (episodeService.findLinkedArticlesAndTopics(sourceId).articles.isEmpty()) {
            throw EpisodeStatusNotAllowedException("Episode $sourceId has no linked articles to recompose")
        }
        val window = episodeWindowResolver.windowOf(source) ?: episodeWindowResolver.resolveForNow(podcast)
        val config = RunConfig.resolve(appProperties, podcast, (overrides ?: RunOverrides()).let { it.copy(bypassLlmCache = it.bypassLlmCache ?: true) })
        val identity = ExperimentRunIdentity("graph-${UUID.randomUUID()}", GRAPH_VARIANT, sourceId)
        val episode = episodeService.createExperimentEpisode(podcast, window, identity)
        return prepareNew(EpisodeGraphContext(podcast, episode.id!!, window, config, sourceId), episode)
    }

    private fun prepareNew(context: EpisodeGraphContext, episode: Episode): PreparedGraphRun {
        val podcast = context.podcast
        val config = context.runConfig
        val episodeId = context.episodeId
        try {
            episodeService.recordRun(episodeId, EpisodePurpose.EXPERIMENT, jsonMapper.writeValueAsString(config))
        } catch (e: Exception) {
            // Without its recorded configuration the run can never resume, so it fails at once.
            episodeService.failEpisode(podcast, e.message ?: "Unknown error", episode)
            throw e
        }
        inFlight.add(episodeId)
        return PreparedGraphRun(context, episode) {
            it.result(GraphRunInput(episodeId), runIdentificationOf(episodeId))
        }
    }

    private fun prepareResume(podcast: Podcast, episode: Episode): PreparedGraphRun {
        requireGraphRun(episode, EpisodeStatus.FAILED)
        val episodeId = episode.id!!
        return claimed(episodeId) {
            val context = contextOf(podcast, episode)
            PreparedGraphRun(context, episodeService.resetForRetry(episode)) {
                it.result(GraphRunInput(episodeId), runIdentificationOf(episodeId))
            }
        }
    }

    private fun prepareReview(podcast: Podcast, episode: Episode, approved: Boolean): PreparedGraphRun {
        requireGraphRun(episode, EpisodeStatus.PENDING_REVIEW)
        val episodeId = episode.id!!
        return claimed(episodeId) {
            PreparedGraphRun(contextOf(podcast, episode), episode) {
                it.resumeResult(runIdentificationOf(episodeId), ReviewDecision(approved))
            }
        }
    }

    /**
     * Claims [episodeId] for one run and prepares it; [execute] releases the claim when the run
     * ends. A claim held by another request is a conflict.
     */
    private fun claimed(episodeId: Long, prepare: () -> PreparedGraphRun): PreparedGraphRun {
        if (!inFlight.add(episodeId)) {
            throw EpisodeStatusNotAllowedException("Episode $episodeId already has a graph run in progress")
        }
        return try {
            prepare()
        } catch (e: Exception) {
            inFlight.remove(episodeId)
            throw e
        }
    }

    private fun requireGraphRun(episode: Episode, status: EpisodeStatus) {
        val episodeId = episode.id!!
        if (episode.purpose != EpisodePurpose.EXPERIMENT || checkpointStore.getLatestSnapshot(runIdentificationOf(episodeId)) == null) {
            throw EpisodeStatusNotAllowedException("Episode $episodeId is not a paused or failed graph run")
        }
        if (episode.status != status) {
            throw EpisodeStatusNotAllowedException("Episode $episodeId is ${episode.status}, not $status")
        }
    }

    private fun launch(run: PreparedGraphRun) {
        graphScope.launch {
            try {
                execute(run)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nothing waits on a background run, so an unexpected failure is recorded on the
                // episode rather than leaving it generating until the next restart.
                log.error("[Graph] Background run for episode {} ended unexpectedly: {}", run.context.episodeId, e.message, e)
                runCatching { episodeService.failEpisode(run.context.podcast, e.message ?: "Unknown error", run.episode) }
                    .onFailure { log.error("[Graph] Could not mark episode {} failed: {}", run.context.episodeId, it.message, it) }
            }
        }
    }

    private suspend fun execute(run: PreparedGraphRun): GraphRunResult =
        try {
            runAgent(run)
        } finally {
            inFlight.remove(run.context.episodeId)
        }

    private suspend fun runAgent(run: PreparedGraphRun): GraphRunResult {
        val context = run.context
        return try {
            // Interruptible, so cancelling the run interrupts the blocked node and its stage.
            val output = runInterruptible(Dispatchers.IO) { run.call(agentFactory.build(context)).output() }
            log.info("[Graph] Run for episode {} finished: {}", context.episodeId, output.status)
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
            if (e.causedByInterrupt()) throw CancellationException("Graph run for episode ${context.episodeId} cancelled").apply { initCause(e) }
            val cause = e.cause ?: e
            log.error("[Graph] Run failed for episode {} (podcast '{}' ({})): {}",
                context.episodeId, context.podcast.name, context.podcast.id, cause.message, cause)
            episodeService.failEpisode(context.podcast, cause.message ?: "Unknown error", run.episode)
            GraphRunResult.Failed(context.episodeId, cause.message)
        }
    }

    private fun contextOf(podcast: Podcast, episode: Episode) =
        EpisodeGraphContext(podcast, episode.id!!, windowOf(episode), runConfigOf(episode), episode.experimentSourceEpisodeId)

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
        /** The experiment variant name of a graph run on a source episode's article set. */
        const val GRAPH_VARIANT = "graph-agents"

        /** One run per episode, so the episode id is enough to find a run's checkpoint again. */
        fun runIdentificationOf(episodeId: Long) = RunIdentification("episode-graph", "episode-$episodeId")
    }
}
