package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.ComposeStageResult
import com.aisummarypodcast.llm.DedupStageResult
import com.aisummarypodcast.llm.LlmPipeline
import com.aisummarypodcast.llm.PipelineResult
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.podcast.EpisodeWindow
import com.aisummarypodcast.podcast.EpisodeWindowResolver
import com.aisummarypodcast.podcast.LinkedArticlesResult
import com.aisummarypodcast.research.BackgroundSource
import com.aisummarypodcast.research.PreComposeResearch
import com.aisummarypodcast.store.Article
import com.aisummarypodcast.store.ArticleRepository
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.Podcast
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.ai.agent.InteractionRequiredException
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore
import java.time.Instant
import java.time.LocalDate

class EpisodeGraphAgentFactoryTest {

    private val llmPipeline = mockk<LlmPipeline>()
    private val agentWebResearch = mockk<AgentWebResearch>()
    private val agentScriptGenerator = mockk<AgentScriptGenerator>()
    private val agentJsonAnswerCaller = mockk<AgentJsonAnswerCaller>()
    private val episodeService = mockk<EpisodeService>(relaxed = true)
    private val windowResolver = mockk<EpisodeWindowResolver>()
    private val articleRepository = mockk<ArticleRepository>()
    // The in-memory store keeps this test free of a database; the application uses SqliteCheckpointStore.
    private val checkpointStore = InMemoryCheckpointStore()
    private val factory = EpisodeGraphAgentFactory(llmPipeline, agentWebResearch, agentScriptGenerator, agentJsonAnswerCaller, episodeService, windowResolver, articleRepository, checkpointStore)

    private val podcast = mockk<Podcast>(relaxed = true)
    private val runConfig = mockk<RunConfig>()
    private val window = EpisodeWindow(Instant.parse("2026-12-02T00:00:00Z"), Instant.parse("2026-12-03T00:00:00Z"))
    private val context = EpisodeGraphContext(podcast, EPISODE_ID, window, runConfig)
    private val run = EpisodeGraphRunner.runIdentificationOf(EPISODE_ID)

    private val article = mockk<Article>(relaxed = true) { every { id } returns 11L }
    private val dedupResult = mockk<DedupStageResult>()
    private val research = PreComposeResearch(listOf(BackgroundSource("q", "Title", "https://example.com", "snippet")), researchCalls = 1)
    private val composeResult = mockk<ComposeStageResult> { every { topicOrder } returns listOf("Topic A") }

    @BeforeEach
    fun setUp() {
        every { episodeService.findById(EPISODE_ID) } returns mockk<Episode>()
        every { windowResolver.episodeDateOf(podcast, window) } returns LocalDate.parse("2026-12-02")
        every { articleRepository.findAllById(listOf(11L)) } returns listOf(article)
        every { episodeService.findLinkedArticlesAndTopics(EPISODE_ID) } returns
            LinkedArticlesResult(listOf(article), listOf("Topic A"), mapOf(11L to "Topic A"))
        coEvery { llmPipeline.aggregateScoreAndFilter(podcast, runConfig, window, EPISODE_ID, agentJsonAnswerCaller, any()) } returns listOf(article)
        coEvery { llmPipeline.dedup(listOf(article), podcast, runConfig, EPISODE_ID, agentJsonAnswerCaller, any()) } returns dedupResult
        coEvery { llmPipeline.researchForCompose(any(), podcast, match { it.webResearch === agentWebResearch }) } returns research
        coEvery { llmPipeline.compose(any(), podcast, match { it.precomputedResearch == research && it.scriptGenerator === agentScriptGenerator }, any()) } returns composeResult
    }

    @Test
    fun `a run on a source episode recomposes its article set with the agent steps and never selects or dedups`() {
        val source = 337L
        val pipelineResult = mockk<PipelineResult> { every { copy(articleTopics = any()) } returns this@mockk }
        every { episodeService.findLinkedArticlesAndTopics(source) } returns
            LinkedArticlesResult(listOf(article), listOf("Topic A"), mapOf(11L to "Topic A"))
        coEvery {
            llmPipeline.recompose(listOf(article), podcast, match {
                it.episodeId == EPISODE_ID && it.webResearch === agentWebResearch && it.scriptGenerator === agentScriptGenerator
            }, any())
        } returns pipelineResult
        coEvery { episodeService.finalizeSandboxEpisode(podcast, pipelineResult, any()) } returns mockk()

        val output = factory.build(context.copy(sourceEpisodeId = source)).result(GraphRunInput(EPISODE_ID), run).output()

        assertEquals(GraphRunOutput(EPISODE_ID, GraphRunStatus.COMPLETED), output)
        coVerify { episodeService.finalizeSandboxEpisode(podcast, pipelineResult, any()) }
        coVerify(exactly = 0) { llmPipeline.aggregateScoreAndFilter(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { llmPipeline.dedup(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a run selects, dedups, composes and finalizes as a sandbox episode`() {
        val output = factory.build(context).result(GraphRunInput(EPISODE_ID), run).output()

        assertEquals(GraphRunOutput(EPISODE_ID, GraphRunStatus.COMPLETED), output)
        verify { episodeService.saveDedupResults(any(), dedupResult) }
        verify { episodeService.saveComposeResult(any(), composeResult) }
        coVerify { episodeService.finalizeGraphSandboxEpisode(EPISODE_ID, podcast, listOf("Topic A"), false) }
        verify(exactly = 0) { episodeService.deleteGeneratingEpisode(any()) }
    }

    @Test
    fun `a run with nothing selected, including a tripped cost gate, deletes its episode and stops`() {
        coEvery { llmPipeline.aggregateScoreAndFilter(podcast, runConfig, window, EPISODE_ID, agentJsonAnswerCaller, any()) } returns null

        val output = factory.build(context).result(GraphRunInput(EPISODE_ID), run).output()

        assertEquals(GraphRunOutput(EPISODE_ID, GraphRunStatus.NOTHING_TO_COMPOSE), output)
        verify { episodeService.deleteGeneratingEpisode(EPISODE_ID) }
        coVerify(exactly = 0) { llmPipeline.dedup(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a run whose articles are all duplicates deletes its episode without composing`() {
        coEvery { llmPipeline.dedup(listOf(article), podcast, runConfig, EPISODE_ID, agentJsonAnswerCaller, any()) } returns null

        val output = factory.build(context).result(GraphRunInput(EPISODE_ID), run).output()

        assertEquals(GraphRunStatus.NOTHING_TO_COMPOSE, output.status)
        verify { episodeService.deleteGeneratingEpisode(EPISODE_ID) }
        coVerify(exactly = 0) { llmPipeline.compose(any(), any(), any(), any()) }
    }

    @Test
    fun `a run that failed in compose resumes there without selecting or deduplicating again`() {
        coEvery { llmPipeline.compose(any(), podcast, any(), any()) } throws IllegalStateException("provider down") andThen composeResult

        assertThrows<RunException> { factory.build(context).result(GraphRunInput(EPISODE_ID), run) }
        val output = factory.build(context).result(GraphRunInput(EPISODE_ID), run).output()

        assertEquals(GraphRunStatus.COMPLETED, output.status)
        coVerify(exactly = 1) { llmPipeline.aggregateScoreAndFilter(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { llmPipeline.dedup(any(), any(), any(), any(), any(), any()) }
        // Research is its own checkpointed node, so the resumed compose gets the kept research.
        coVerify(exactly = 1) { llmPipeline.researchForCompose(any(), any(), any()) }
        coVerify(exactly = 2) { llmPipeline.compose(any(), any(), any(), any()) }
    }

    @Test
    fun `dedup receives the selected articles in selection order whatever order the database returns`() {
        val second = mockk<Article>(relaxed = true) { every { id } returns 12L }
        coEvery { llmPipeline.aggregateScoreAndFilter(podcast, runConfig, window, EPISODE_ID, agentJsonAnswerCaller, any()) } returns listOf(article, second)
        every { articleRepository.findAllById(listOf(11L, 12L)) } returns listOf(second, article)
        coEvery { llmPipeline.dedup(any(), podcast, runConfig, EPISODE_ID, agentJsonAnswerCaller, any()) } returns null

        factory.build(context).result(GraphRunInput(EPISODE_ID), run)

        coVerify { llmPipeline.dedup(listOf(article, second), podcast, runConfig, EPISODE_ID, agentJsonAnswerCaller, any()) }
    }

    @Test
    fun `a podcast that requires review pauses after finalize and an approval resumes without composing again`() {
        every { podcast.requireReview } returns true

        val pause = assertThrows<InteractionRequiredException> { factory.build(context).result(GraphRunInput(EPISODE_ID), run) }
        assertEquals(ReviewRequest(EPISODE_ID), pause.payload)
        coVerify { episodeService.finalizeGraphSandboxEpisode(EPISODE_ID, podcast, listOf("Topic A"), true) }

        // A fresh agent stands in for an application restart between the pause and the review.
        val output = factory.build(context).resumeResult(run, ReviewDecision(approved = true)).output()

        assertEquals(GraphRunOutput(EPISODE_ID, GraphRunStatus.APPROVED), output)
        verify { episodeService.recordGraphSandboxReview(EPISODE_ID, true) }
        coVerify(exactly = 1) { llmPipeline.compose(any(), any(), any(), any()) }
        coVerify(exactly = 1) { episodeService.finalizeGraphSandboxEpisode(any(), any(), any(), any()) }
    }

    @Test
    fun `a rejected review discards the episode`() {
        every { podcast.requireReview } returns true
        assertThrows<InteractionRequiredException> { factory.build(context).result(GraphRunInput(EPISODE_ID), run) }

        val output = factory.build(context).resumeResult(run, ReviewDecision(approved = false)).output()

        assertEquals(GraphRunOutput(EPISODE_ID, GraphRunStatus.DISCARDED), output)
        verify { episodeService.recordGraphSandboxReview(EPISODE_ID, false) }
    }

    @Test
    fun `a podcast without review completes without pausing`() {
        every { podcast.requireReview } returns false

        val output = factory.build(context).result(GraphRunInput(EPISODE_ID), run).output()

        assertEquals(GraphRunStatus.COMPLETED, output.status)
        coVerify { episodeService.finalizeGraphSandboxEpisode(EPISODE_ID, podcast, listOf("Topic A"), false) }
        verify(exactly = 0) { episodeService.recordGraphSandboxReview(any(), any()) }
    }

    private companion object {
        const val EPISODE_ID = 42L
    }
}
