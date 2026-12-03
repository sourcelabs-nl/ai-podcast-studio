package com.aisummarypodcast.agent

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.llm.ProviderPreferences
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.llm.RunOverrides
import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.podcast.ExperimentRunIdentity
import com.aisummarypodcast.podcast.LinkedArticlesResult
import com.aisummarypodcast.podcast.EpisodeStatusNotAllowedException
import com.aisummarypodcast.podcast.EpisodeWindow
import com.aisummarypodcast.podcast.EpisodeWindowResolver
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.EpisodePurpose
import com.aisummarypodcast.store.EpisodeStatus
import com.aisummarypodcast.store.Podcast
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.ai.agent.AgentRunResult
import org.springframework.ai.agent.InteractionRequiredException
import org.springframework.ai.agent.ResumeState
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.checkpoint.CheckpointStore
import org.springframework.ai.agent.graph.GraphAgent
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class EpisodeGraphRunnerTest {

    private val jsonMapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val runConfig = RunConfig(emptyMap(), emptyMap(), ProviderPreferences.DEFAULT, 1000, null, false)
    private val appProperties = mockk<AppProperties>()
    private val agentFactory = mockk<EpisodeGraphAgentFactory>()
    private val episodeService = mockk<EpisodeService>(relaxed = true)
    private val windowResolver = mockk<EpisodeWindowResolver>()
    private val checkpointStore = mockk<CheckpointStore>()
    private val runner = EpisodeGraphRunner(agentFactory, episodeService, windowResolver, checkpointStore, appProperties, jsonMapper)
    private val podcast = mockk<Podcast>(relaxed = true)
    private val agent = mockk<GraphAgent<GraphRunInput, GraphRunOutput>>()
    private val window = EpisodeWindow(Instant.parse("2026-12-02T00:00:00Z"), Instant.parse("2026-12-03T00:00:00Z"))
    private val run = EpisodeGraphRunner.runIdentificationOf(EPISODE_ID)

    @BeforeEach
    fun setUp() {
        every { checkpointStore.getLatestSnapshot(run) } returns mockk<ResumeState>()
    }

    @AfterEach
    fun tearDown() = unmockkObject(RunConfig.Companion)

    private fun episode(
        status: EpisodeStatus,
        purpose: EpisodePurpose = EpisodePurpose.EXPERIMENT,
        runConfigJson: String? = jsonMapper.writeValueAsString(runConfig)
    ) = Episode(
        id = EPISODE_ID, podcastId = "p1", generatedAt = "now", scriptText = "", status = status, purpose = purpose,
        windowStart = window.startIso, windowEnd = window.end.toString(), runConfigJson = runConfigJson
    )

    private fun agentFails(cause: Throwable) {
        every { agentFactory.build(any()) } returns agent
        every { agent.result(any(), any()) } throws RunException(run, cause)
    }

    private fun agentReturns(output: GraphRunOutput) = mockk<AgentRunResult<GraphRunOutput>> { every { output() } returns output }

    @Test
    fun `start creates an experiment episode that leaves the schedule alone and runs it under the episode's run id`() = runTest {
        mockkObject(RunConfig.Companion)
        every { RunConfig.resolve(appProperties, podcast, null) } returns runConfig
        every { episodeService.createGeneratingEpisode(podcast, window, updateLastGenerated = false) } returns episode(EpisodeStatus.GENERATING)
        val output = GraphRunOutput(EPISODE_ID, GraphRunStatus.COMPLETED)
        every { agentFactory.build(EpisodeGraphContext(podcast, EPISODE_ID, window, runConfig)) } returns agent
        every { agent.result(GraphRunInput(EPISODE_ID), run) } returns agentReturns(output)

        val result = runner.start(podcast, window)

        assertEquals(GraphRunResult.Finished(output), result)
        verify { episodeService.recordRun(EPISODE_ID, EpisodePurpose.EXPERIMENT, jsonMapper.writeValueAsString(runConfig)) }
    }

    @Test
    fun `a run on a source episode is an experiment episode of that source, bypassing the cache like an experiment run`() = runTest {
        mockkObject(RunConfig.Companion)
        val source = episode(EpisodeStatus.GENERATED, purpose = EpisodePurpose.SCHEDULED).copy(id = 337L)
        val overrides = slot<RunOverrides>()
        every { RunConfig.resolve(appProperties, podcast, capture(overrides)) } returns runConfig
        every { episodeService.findLinkedArticlesAndTopics(337L) } returns LinkedArticlesResult(listOf(mockk()), emptyList(), emptyMap())
        every { windowResolver.windowOf(source) } returns window
        val identity = slot<ExperimentRunIdentity>()
        every { episodeService.createExperimentEpisode(podcast, window, capture(identity)) } returns episode(EpisodeStatus.GENERATING)
        val built = slot<EpisodeGraphContext>()
        every { agentFactory.build(capture(built)) } returns agent
        every { agent.result(GraphRunInput(EPISODE_ID), run) } returns agentReturns(GraphRunOutput(EPISODE_ID, GraphRunStatus.COMPLETED))

        runner.startFromEpisodeInBackground(podcast, source)

        assertEquals(true, overrides.captured.bypassLlmCache)
        assertEquals(337L, identity.captured.sourceEpisodeId)
        assertEquals(EpisodeGraphRunner.GRAPH_VARIANT, identity.captured.variant)
        verify(timeout = 2_000) { agentFactory.build(any()) }
        assertEquals(337L, built.captured.sourceEpisodeId)
    }

    @Test
    fun `a run on a source episode without articles is refused before any episode exists`() = runTest {
        val source = episode(EpisodeStatus.GENERATED, purpose = EpisodePurpose.SCHEDULED).copy(id = 337L)
        every { episodeService.findLinkedArticlesAndTopics(337L) } returns LinkedArticlesResult(emptyList(), emptyList(), emptyMap())

        assertThrows<EpisodeStatusNotAllowedException> { runner.startFromEpisodeInBackground(podcast, source) }
        verify(exactly = 0) { episodeService.createExperimentEpisode(any(), any(), any()) }
    }

    @Test
    fun `a run on an experiment episode is refused, as an experiment on one is`() = runTest {
        val experiment = episode(EpisodeStatus.GENERATED).copy(id = 338L)

        assertThrows<EpisodeStatusNotAllowedException> { runner.startFromEpisodeInBackground(podcast, experiment) }
        verify(exactly = 0) { episodeService.createExperimentEpisode(any(), any(), any()) }
    }

    @Test
    fun `resume rejects an episode that did not fail`() = runTest {
        val error = assertThrows<EpisodeStatusNotAllowedException> { runner.resume(podcast, episode(EpisodeStatus.GENERATED)) }

        assertEquals("Episode $EPISODE_ID is GENERATED, not FAILED", error.message)
        verify(exactly = 0) { episodeService.resetForRetry(any()) }
    }

    @Test
    fun `resume rejects a regular episode, so it never ends up in the graph`() = runTest {
        assertThrows<EpisodeStatusNotAllowedException> {
            runner.resume(podcast, episode(EpisodeStatus.FAILED, purpose = EpisodePurpose.SCHEDULED))
        }
        verify(exactly = 0) { agentFactory.build(any()) }
    }

    @Test
    fun `resume rejects an experiment episode without a graph checkpoint`() = runTest {
        every { checkpointStore.getLatestSnapshot(run) } returns null

        assertThrows<EpisodeStatusNotAllowedException> { runner.resume(podcast, episode(EpisodeStatus.FAILED)) }
        verify(exactly = 0) { agentFactory.build(any()) }
    }

    @Test
    fun `resume rejects an episode without a recorded run configuration`() = runTest {
        assertThrows<IllegalStateException> { runner.resume(podcast, episode(EpisodeStatus.FAILED, runConfigJson = null)) }
        verify(exactly = 0) { episodeService.resetForRetry(any()) }
    }

    @Test
    fun `a failed graph run marks its episode failed and reports the cause`() = runTest {
        val failed = episode(EpisodeStatus.FAILED)
        every { episodeService.resetForRetry(failed) } returns failed
        agentFails(IllegalStateException("provider down"))

        val result = runner.resume(podcast, failed)

        assertEquals(GraphRunResult.Failed(EPISODE_ID, "provider down"), result)
        verify { episodeService.failEpisode(podcast, "provider down", failed) }
        verify { agentFactory.build(match { it.runConfig == runConfig && it.window == window }) }
    }

    @Test
    fun `a cancelled graph run propagates the cancellation and does not fail its episode`() = runTest {
        val failed = episode(EpisodeStatus.FAILED)
        every { episodeService.resetForRetry(failed) } returns failed
        agentFails(CancellationException("shutting down"))

        assertThrows<CancellationException> { runner.resume(podcast, failed) }
        verify(exactly = 0) { episodeService.failEpisode(any(), any(), any()) }
    }

    @Test
    fun `cancelling a run interrupts its blocked stage and does not fail its episode`() = kotlinx.coroutines.runBlocking {
        val failed = episode(EpisodeStatus.FAILED)
        every { episodeService.resetForRetry(failed) } returns failed
        every { agentFactory.build(any()) } returns agent
        val running = CountDownLatch(1)
        every { agent.result(any(), any()) } answers {
            running.countDown()
            try {
                Thread.sleep(10_000)
            } catch (e: InterruptedException) {
                throw RunException(run, e)
            }
            agentReturns(GraphRunOutput(EPISODE_ID, GraphRunStatus.COMPLETED))
        }

        val job = launch(Dispatchers.IO) { runner.resume(podcast, failed) }
        running.await(5, TimeUnit.SECONDS)
        withTimeout(2_000) { job.cancelAndJoin() }

        assertTrue(job.isCancelled)
        verify(exactly = 0) { episodeService.failEpisode(any(), any(), any()) }
    }

    @Test
    fun `a run that pauses for review reports that it awaits review and is not failed`() = runTest {
        val failed = episode(EpisodeStatus.FAILED)
        every { episodeService.resetForRetry(failed) } returns failed
        every { agentFactory.build(any()) } returns agent
        every { agent.result(any(), any()) } throws InteractionRequiredException(ReviewRequest(EPISODE_ID), run, "review")

        val result = runner.resume(podcast, failed)

        assertEquals(GraphRunResult.AwaitingReview(EPISODE_ID), result)
        verify(exactly = 0) { episodeService.failEpisode(any(), any(), any()) }
        // A run resumed after a failure past the pause reaches it with the episode reset to
        // GENERATING; it must land back at PENDING_REVIEW, or review() would reject it.
        verify { episodeService.markGraphSandboxAwaitingReview(EPISODE_ID) }
    }

    @Test
    fun `review resumes the paused run with the reviewer's decision`() = runTest {
        every { agentFactory.build(any()) } returns agent
        val output = GraphRunOutput(EPISODE_ID, GraphRunStatus.APPROVED)
        every { agent.resumeResult(run, ReviewDecision(true)) } returns agentReturns(output)

        val result = runner.review(podcast, episode(EpisodeStatus.PENDING_REVIEW), approved = true)

        assertEquals(GraphRunResult.Finished(output), result)
    }

    @Test
    fun `review rejects an episode that is not awaiting review`() = runTest {
        val error = assertThrows<EpisodeStatusNotAllowedException> {
            runner.review(podcast, episode(EpisodeStatus.GENERATED), approved = true)
        }

        assertEquals("Episode $EPISODE_ID is GENERATED, not PENDING_REVIEW", error.message)
        verify(exactly = 0) { agentFactory.build(any()) }
    }

    @Test
    fun `a second request for an episode whose run is still in flight is a conflict`() {
        val failed = episode(EpisodeStatus.FAILED)
        every { episodeService.resetForRetry(failed) } returns failed
        every { agentFactory.build(any()) } returns agent
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        every { agent.result(any(), any()) } answers {
            running.countDown()
            release.await(5, TimeUnit.SECONDS)
            agentReturns(GraphRunOutput(EPISODE_ID, GraphRunStatus.COMPLETED))
        }

        runner.resumeInBackground(podcast, failed)
        running.await(5, TimeUnit.SECONDS)
        val error = assertThrows<EpisodeStatusNotAllowedException> { runner.resumeInBackground(podcast, failed) }
        release.countDown()

        assertEquals("Episode $EPISODE_ID already has a graph run in progress", error.message)
    }

    @Test
    fun `a start whose run configuration cannot be recorded fails its episode at once`() = runTest {
        mockkObject(RunConfig.Companion)
        every { RunConfig.resolve(appProperties, podcast, null) } returns runConfig
        val generating = episode(EpisodeStatus.GENERATING)
        every { episodeService.createGeneratingEpisode(podcast, window, updateLastGenerated = false) } returns generating
        every { episodeService.recordRun(any(), any(), any()) } throws IllegalStateException("database busy")

        assertThrows<IllegalStateException> { runner.start(podcast, window) }
        verify { episodeService.failEpisode(podcast, "database busy", generating) }
        verify(exactly = 0) { agentFactory.build(any()) }
    }

    private companion object {
        const val EPISODE_ID = 42L
    }
}
