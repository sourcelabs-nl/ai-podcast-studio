package com.aisummarypodcast.agent

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.llm.ProviderPreferences
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.podcast.EpisodeWindow
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.EpisodePurpose
import com.aisummarypodcast.store.EpisodeStatus
import com.aisummarypodcast.store.Podcast
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.ai.agent.AgentRunResult
import org.springframework.ai.agent.InteractionRequiredException
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.graph.GraphAgent
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule
import java.time.Instant

class EpisodeGraphRunnerTest {

    private val jsonMapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val runConfig = RunConfig(emptyMap(), emptyMap(), ProviderPreferences.DEFAULT, 1000, null, false)
    private val appProperties = mockk<AppProperties>()
    private val agentFactory = mockk<EpisodeGraphAgentFactory>()
    private val episodeService = mockk<EpisodeService>(relaxed = true)
    private val runner = EpisodeGraphRunner(agentFactory, episodeService, appProperties, jsonMapper)
    private val podcast = mockk<Podcast>(relaxed = true)
    private val agent = mockk<GraphAgent<GraphRunInput, GraphRunOutput>>()
    private val window = EpisodeWindow(Instant.parse("2026-12-02T00:00:00Z"), Instant.parse("2026-12-03T00:00:00Z"))

    @AfterEach
    fun tearDown() = unmockkObject(RunConfig.Companion)

    private fun episode(status: EpisodeStatus, runConfigJson: String? = jsonMapper.writeValueAsString(runConfig)) =
        mockk<Episode>(relaxed = true) {
            every { id } returns EPISODE_ID
            every { this@mockk.status } returns status
            every { windowStart } returns window.startIso
            every { windowEnd } returns window.end.toString()
            every { this@mockk.runConfigJson } returns runConfigJson
        }

    private fun agentFails(cause: Throwable) {
        every { agentFactory.build(any()) } returns agent
        every { agent.result(any(), any()) } throws RunException(EpisodeGraphRunner.runIdentificationOf(EPISODE_ID), cause)
    }

    @Test
    fun `start creates an experiment episode that leaves the schedule alone and runs it under the episode's run id`() = runTest {
        mockkObject(RunConfig.Companion)
        every { RunConfig.resolve(appProperties, podcast, null) } returns runConfig
        every { episodeService.createGeneratingEpisode(podcast, window, updateLastGenerated = false) } returns episode(EpisodeStatus.GENERATING)
        val output = GraphRunOutput(EPISODE_ID, GraphRunStatus.COMPLETED)
        every { agentFactory.build(EpisodeGraphContext(podcast, EPISODE_ID, window, runConfig)) } returns agent
        every { agent.result(GraphRunInput(EPISODE_ID), EpisodeGraphRunner.runIdentificationOf(EPISODE_ID)) } returns
            mockk<AgentRunResult<GraphRunOutput>> { every { output() } returns output }

        val result = runner.start(podcast, window)

        assertEquals(GraphRunResult.Finished(output), result)
        verify { episodeService.recordRun(EPISODE_ID, EpisodePurpose.EXPERIMENT, jsonMapper.writeValueAsString(runConfig)) }
    }

    @Test
    fun `resume rejects an episode that did not fail`() = runTest {
        every { episodeService.findById(EPISODE_ID) } returns episode(EpisodeStatus.GENERATED)

        val error = assertThrows<IllegalArgumentException> { runner.resume(podcast, EPISODE_ID) }

        assertEquals("Only a failed graph run resumes, episode $EPISODE_ID is GENERATED", error.message)
        verify(exactly = 0) { episodeService.resetForRetry(any()) }
    }

    @Test
    fun `resume rejects an unknown episode`() = runTest {
        every { episodeService.findById(EPISODE_ID) } returns null

        assertThrows<IllegalArgumentException> { runner.resume(podcast, EPISODE_ID) }
    }

    @Test
    fun `resume rejects an episode without a recorded run configuration`() = runTest {
        every { episodeService.findById(EPISODE_ID) } returns episode(EpisodeStatus.FAILED, runConfigJson = null)

        assertThrows<IllegalStateException> { runner.resume(podcast, EPISODE_ID) }
        verify(exactly = 0) { episodeService.resetForRetry(any()) }
    }

    @Test
    fun `a failed graph run marks its episode failed and reports the cause`() = runTest {
        val failed = episode(EpisodeStatus.FAILED)
        every { episodeService.findById(EPISODE_ID) } returns failed
        every { episodeService.resetForRetry(failed) } returns failed
        agentFails(IllegalStateException("provider down"))

        val result = runner.resume(podcast, EPISODE_ID)

        assertEquals(GraphRunResult.Failed(EPISODE_ID, "provider down"), result)
        verify { episodeService.failEpisode(podcast, "provider down", failed) }
        verify { agentFactory.build(match { it.runConfig == runConfig && it.window == window }) }
    }

    @Test
    fun `a cancelled graph run propagates the cancellation and does not fail its episode`() = runTest {
        val failed = episode(EpisodeStatus.FAILED)
        every { episodeService.findById(EPISODE_ID) } returns failed
        every { episodeService.resetForRetry(failed) } returns failed
        agentFails(CancellationException("shutting down"))

        assertThrows<CancellationException> { runner.resume(podcast, EPISODE_ID) }
        verify(exactly = 0) { episodeService.failEpisode(any(), any(), any()) }
    }

    @Test
    fun `a run that pauses for review reports that it awaits review and is not failed`() = runTest {
        val failed = episode(EpisodeStatus.FAILED)
        every { episodeService.findById(EPISODE_ID) } returns failed
        every { episodeService.resetForRetry(failed) } returns failed
        every { agentFactory.build(any()) } returns agent
        every { agent.result(any(), any()) } throws
            InteractionRequiredException(ReviewRequest(EPISODE_ID), EpisodeGraphRunner.runIdentificationOf(EPISODE_ID), "review")

        val result = runner.resume(podcast, EPISODE_ID)

        assertEquals(GraphRunResult.AwaitingReview(EPISODE_ID), result)
        verify(exactly = 0) { episodeService.failEpisode(any(), any(), any()) }
        // A run resumed after a failure past the pause reaches it with the episode reset to
        // GENERATING; it must land back at PENDING_REVIEW, or review() would reject it.
        verify { episodeService.markGraphSandboxAwaitingReview(EPISODE_ID) }
    }

    @Test
    fun `review resumes the paused run with the reviewer's decision`() = runTest {
        every { episodeService.findById(EPISODE_ID) } returns episode(EpisodeStatus.PENDING_REVIEW)
        every { agentFactory.build(any()) } returns agent
        val output = GraphRunOutput(EPISODE_ID, GraphRunStatus.APPROVED)
        every { agent.resumeResult(EpisodeGraphRunner.runIdentificationOf(EPISODE_ID), ReviewDecision(true)) } returns
            mockk<AgentRunResult<GraphRunOutput>> { every { output() } returns output }

        val result = runner.review(podcast, EPISODE_ID, approved = true)

        assertEquals(GraphRunResult.Finished(output), result)
    }

    @Test
    fun `review rejects an episode that is not awaiting review`() = runTest {
        every { episodeService.findById(EPISODE_ID) } returns episode(EpisodeStatus.GENERATED)

        val error = assertThrows<IllegalArgumentException> { runner.review(podcast, EPISODE_ID, approved = true) }

        assertEquals("Episode $EPISODE_ID is GENERATED, not awaiting review", error.message)
        verify(exactly = 0) { agentFactory.build(any()) }
    }

    private companion object {
        const val EPISODE_ID = 42L
    }
}
