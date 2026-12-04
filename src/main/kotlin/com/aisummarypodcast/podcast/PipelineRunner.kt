package com.aisummarypodcast.podcast

import com.aisummarypodcast.agent.PipelineGraphContext
import com.aisummarypodcast.agent.PipelineGraphFactory
import com.aisummarypodcast.agent.PipelineRunInput
import com.aisummarypodcast.agent.PipelineRunStatus
import com.aisummarypodcast.agent.ProgressCallback
import com.aisummarypodcast.agent.NothingToComposeOnRetryException
import com.aisummarypodcast.agent.isCancellationOfCaller
import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.store.Episode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.RunIdentification
import org.springframework.ai.agent.checkpoint.CheckpointStore
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper

/**
 * The only way the pipeline is run. A route describes its run as a [RunSpec]; the runner runs it as
 * the graph [PipelineGraphFactory] builds for that spec, whose steps call the stages of
 * [com.aisummarypodcast.llm.LlmPipeline] and apply the outcome.
 *
 * The run's [RunConfig] is resolved once, from the app defaults, the podcast and the spec's
 * overrides, and passed to every stage. A run that writes to an episode records its purpose and
 * that configuration on the episode before the first stage, and is checkpointed under the episode
 * id. A retry resumes that checkpoint after its last completed step; without one it starts at the
 * step its [ResumePoint] names. Any other run starts fresh.
 *
 * A run that writes to an episode never throws, except for cancellation: a failure is handled per
 * purpose and returned as [RunResult.Failed]. A [RunOutcome.Transient] run lets its failure
 * propagate, since there is no episode to record it on and its caller reports it.
 */
@Service
class PipelineRunner(
    private val graphFactory: PipelineGraphFactory,
    private val episodeService: EpisodeService,
    private val eventPublisher: ApplicationEventPublisher,
    private val checkpointStore: CheckpointStore,
    private val appProperties: AppProperties,
    private val jsonMapper: JsonMapper
) {

    private val log = LoggerFactory.getLogger(javaClass)

    suspend fun run(spec: RunSpec): RunResult {
        val config = RunConfig.resolve(appProperties, spec.podcast, spec.overrides)
        val outcome = spec.outcome
        if (outcome is RunOutcome.Transient) return preview(spec, config, outcome)

        val episode = spec.episode!!
        val runId = PipelineGraphFactory.runIdentificationOf(episode.id!!)
        return try {
            episodeService.recordRun(episode.id, spec.purpose.episodePurpose()!!, jsonMapper.writeValueAsString(config))
            // Only a retry continues an earlier run; a checkpoint any other run finds is stale.
            if (spec.purpose != RunPurpose.RETRY) checkpointStore.delete(runId)
            val context = PipelineGraphContext(spec, config, progressReporter(spec, episode.id))
            val output = runGraph(episode.id) { graphFactory.build(context).result(PipelineRunInput(episode.id), runId).output() }
            when (output.status) {
                PipelineRunStatus.NOTHING_TO_COMPOSE -> RunResult.NothingToCompose
                PipelineRunStatus.COMPLETED -> RunResult.Completed(
                    context.finished ?: throw IllegalStateException("Run for episode ${episode.id} completed without an episode")
                )
            }
        } catch (e: CancellationException) {
            if (!isResumableByRetry(spec)) dropCheckpoint(runId)
            throw e
        } catch (e: Exception) {
            val result = fail(spec, episode, e)
            if (!isResumableByRetry(spec) || e is NothingToComposeOnRetryException) dropCheckpoint(runId)
            result
        }
    }

    /** A checkpoint that cannot be resumed is removed; failing to remove it must not fail the run's handling. */
    private fun dropCheckpoint(runId: RunIdentification) {
        try {
            checkpointStore.delete(runId)
        } catch (e: Exception) {
            log.warn("[Pipeline] Could not remove checkpoint {}: {}", runId.runId(), e.message)
        }
    }

    private suspend fun preview(spec: RunSpec, config: RunConfig, outcome: RunOutcome.Transient): RunResult {
        val context = PipelineGraphContext(spec, config, outcome.onProgress)
        val output = runGraph(null) { graphFactory.buildPreview(context).result(PipelineRunInput(0)).output() }
        return RunResult.Previewed(output.preview)
    }

    /**
     * Runs a graph on an I/O thread, interruptibly, so cancelling the run interrupts the blocked
     * step. A step's failure arrives wrapped in [RunException] and is unwrapped to the stage's own
     * exception; a cancelled step is rethrown as cancellation, and its checkpoint stays.
     */
    private suspend fun <T> runGraph(episodeId: Long?, call: () -> T): T =
        try {
            runInterruptible(Dispatchers.IO) { call() }
        } catch (e: RunException) {
            if (e.isCancellationOfCaller()) throw CancellationException("Run for episode $episodeId cancelled").apply { initCause(e) }
            throw (e.cause as? Exception) ?: e
        }

    /**
     * A retry rebuilds a window or focus run with the Deliver outcome, so only such a run's
     * checkpoint can be resumed. Any other failed run starts fresh when it is retried.
     */
    private fun isResumableByRetry(spec: RunSpec): Boolean =
        spec.outcome is RunOutcome.Deliver && spec.input !is RunInput.ArticleSet

    /**
     * Emits every stage as an SSE event. Every run but a regeneration also persists the stage on
     * the episode, on a transition only: per-article scoring reports "scoring" repeatedly.
     */
    private fun progressReporter(spec: RunSpec, episodeId: Long): ProgressCallback {
        val persistStage = spec.purpose != RunPurpose.REGENERATE
        var lastStage: String? = null
        return { stage, detail ->
            if (persistStage && stage != lastStage) {
                episodeService.updatePipelineStage(episodeId, stage)
                lastStage = stage
            }
            eventPublisher.publishEvent(
                PodcastEvent(this, spec.podcast.id, "episode", episodeId, "episode.stage", detail + ("stage" to stage))
            )
        }
    }

    /**
     * A failed feedback recompose leaves the episode as it was, since its previous script is still a
     * valid one to review. Any other failed run fails its episode.
     */
    private fun fail(spec: RunSpec, episode: Episode, e: Exception): RunResult {
        val podcast = spec.podcast
        log.error("[Pipeline] {} run failed for episode {} (podcast '{}' ({})): {}",
            spec.purpose, episode.id, podcast.name, podcast.id, e.message, e)
        if (spec.outcome is RunOutcome.Review) {
            episodeService.clearPipelineStage(episode.id!!)
            eventPublisher.publishEvent(
                PodcastEvent(this, podcast.id, "episode", episode.id, "episode.recompose_failed",
                    mapOf("episodeNumber" to episode.id, "error" to (e.message ?: "Unknown error")))
            )
            return RunResult.Failed(episode = null, errorMessage = e.message)
        }
        val failed = episodeService.failEpisode(podcast, e.message ?: "Unknown error", episode)
        return RunResult.Failed(episode = failed, errorMessage = e.message)
    }
}
