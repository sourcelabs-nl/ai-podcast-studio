package com.aisummarypodcast.podcast

import com.aisummarypodcast.llm.ArticleEligibilityService
import com.aisummarypodcast.llm.ComposeStageResult
import com.aisummarypodcast.llm.DedupStageResult
import com.aisummarypodcast.llm.EpisodeRecapGenerator
import com.aisummarypodcast.llm.FilteredArticle
import com.aisummarypodcast.llm.LlmCostSource
import com.aisummarypodcast.llm.ModelResolver
import com.aisummarypodcast.llm.PipelineResult
import com.aisummarypodcast.llm.PipelineStage
import com.aisummarypodcast.llm.RecapResult
import com.aisummarypodcast.llm.TokenUsage
import com.aisummarypodcast.llm.ResolvedModel
import com.aisummarypodcast.store.Article
import com.aisummarypodcast.store.ArticleRepository
import com.aisummarypodcast.store.CostStage
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.ScoreAttribution
import com.aisummarypodcast.store.EpisodeArticle
import com.aisummarypodcast.store.EpisodeArticleRepository
import com.aisummarypodcast.store.EpisodePurpose
import com.aisummarypodcast.store.EpisodeRepository
import com.aisummarypodcast.store.EpisodeStatus
import com.aisummarypodcast.store.Podcast
import com.aisummarypodcast.store.PodcastRepository
import com.aisummarypodcast.store.PostArticleRepository
import com.aisummarypodcast.tts.TtsPipeline
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.springframework.context.ApplicationEventPublisher

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import com.aisummarypodcast.llm.EpisodeCandidate
import com.aisummarypodcast.store.CandidateOutcome
import org.springframework.data.repository.findByIdOrNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.*

class EpisodeServiceTest {

    private val episodeRepository = mockk<EpisodeRepository>()
    private val podcastRepository = mockk<PodcastRepository> {
        every { findById(any<String>()) } answers { Optional.of(Podcast(id = firstArg(), userId = "u1", name = "Test", topic = "tech")) }
    }
    private val ttsPipeline = mockk<TtsPipeline>()
    private val episodeArticleRepository = mockk<EpisodeArticleRepository> {
        every { save(any()) } answers { firstArg() }
        every { insertIgnore(any(), any(), any(), any(), any()) } returns Unit
    }
    private val articleRepository = mockk<ArticleRepository> {
        every { findById(any<Long>()) } returns Optional.empty()
        every { save(any()) } answers { firstArg() }
    }
    private val episodeRecapGenerator = mockk<EpisodeRecapGenerator>()
    private val modelResolver = mockk<ModelResolver>()
    private val postArticleRepository = mockk<PostArticleRepository>()
    private val episodeSourcesGenerator = mockk<EpisodeSourcesGenerator>(relaxed = true)
    private val articleEligibilityService = mockk<ArticleEligibilityService> {
        every { canResetArticle(any()) } returns true
    }
    private val eventPublisher = mockk<ApplicationEventPublisher>(relaxed = true)

    private val filterModelDef = ResolvedModel(provider = "openrouter", model = "anthropic/claude-haiku-4.5", cost = null, stage = PipelineStage.FILTER)

    private val audioGenerationService = mockk<AudioGenerationService>(relaxed = true)

    private val episodeCandidateArticleRepository =
        mockk<com.aisummarypodcast.store.EpisodeCandidateArticleRepository>(relaxed = true)

    private val llmCallRepository = mockk<com.aisummarypodcast.store.LlmCallRepository>(relaxed = true)

    private val researchSourceRepository = mockk<com.aisummarypodcast.store.EpisodeResearchSourceRepository>(relaxed = true)

    // Judge mode is OFF: scoring is not under test here, and background judging must not fire.
    private val appProperties = mockk<com.aisummarypodcast.config.AppProperties>(relaxed = true) {
        every { eval } returns com.aisummarypodcast.config.EvalProperties(
            com.aisummarypodcast.config.JudgeProperties(com.aisummarypodcast.config.JudgeMode.OFF, null)
        )
    }

    private val episodeService = EpisodeService(
        episodeRepository, podcastRepository, ttsPipeline,
        episodeArticleRepository, episodeCandidateArticleRepository, articleRepository, episodeRecapGenerator, modelResolver,
        postArticleRepository, episodeSourcesGenerator, articleEligibilityService, eventPublisher,
        audioGenerationService, mockk<com.aisummarypodcast.eval.EvaluationRunRecorder>(relaxed = true),
        llmCallRepository,
        appProperties,
        researchSourceRepository,
        mockk(relaxed = true)
    )

    private val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")

    private fun setupRecapMocks(podcast: Podcast) {
        every { modelResolver.resolve(any(), PipelineStage.FILTER) } returns filterModelDef
        coEvery { episodeRecapGenerator.generate(any(), podcast, filterModelDef, any(), 5L) } returns RecapResult(
            recap = "Recap text.", usage = TokenUsage(800, 60), costCents = 0,
            costSource = LlmCostSource.TABLE
        )
    }

    // --- createEpisodeFromPipelineResult tests ---

    @Test
    fun `creates PENDING_REVIEW episode when requireReview is true`() = runTest {
        val reviewPodcast = podcast.copy(requireReview = true)
        val result = PipelineResult(
            script = "Script", filterModel = "filter", composeModel = "compose",
            processedArticleIds = listOf(10L, 20L)
        )
        every { episodeRepository.save(any()) } answers { firstArg<Episode>().copy(id = 5) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(reviewPodcast)

        val episode = episodeService.createEpisodeFromPipelineResult(reviewPodcast, result)

        assertEquals(EpisodeStatus.PENDING_REVIEW, episode.status)
        verify { episodeArticleRepository.insertIgnore(5L, 10L, null, null) }
        verify { episodeArticleRepository.insertIgnore(5L, 20L, null, null) }
    }

    @Test
    fun `creates un-approved episode when requirePublishApproval is true`() = runTest {
        val approvalPodcast = podcast.copy(requirePublishApproval = true)
        val result = PipelineResult(
            script = "Script", filterModel = "filter", composeModel = "compose",
            processedArticleIds = listOf(10L)
        )
        val saved = mutableListOf<Episode>()
        every { episodeRepository.save(capture(saved)) } answers { firstArg<Episode>().copy(id = 5) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        coEvery { ttsPipeline.generateForExistingEpisode(any(), approvalPodcast) } answers { firstArg<Episode>().copy(status = EpisodeStatus.GENERATED) }
        setupRecapMocks(approvalPodcast)

        episodeService.createEpisodeFromPipelineResult(approvalPodcast, result)

        assertTrue(saved.any { !it.publishApproved }, "expected the episode to be saved un-approved for publication")
    }

    @Test
    fun `approveForPublication sets publishApproved true`() {
        val episode = Episode(id = 9L, podcastId = "p1", generatedAt = "2025-01-01T00:00:00Z", scriptText = "s", status = EpisodeStatus.GENERATED, publishApproved = false)
        every { episodeRepository.findById(9L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        val result = episodeService.approveForPublication(episode, podcast)

        assertTrue(result.publishApproved)
        verify { episodeRepository.save(match { it.publishApproved }) }
    }

    @Test
    fun `creates GENERATED episode with TTS when requireReview is false`() = runTest {
        val result = PipelineResult(
            script = "Script", filterModel = "filter", composeModel = "compose",
            processedArticleIds = listOf(10L)
        )
        coEvery { ttsPipeline.generateForExistingEpisode(any(), podcast) } answers {
            firstArg<Episode>().copy(audioFilePath = "/audio.mp3", durationSeconds = 60, status = EpisodeStatus.GENERATED)
        }
        every { episodeRepository.save(any()) } answers { firstArg<Episode>().copy(id = 5) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(podcast)

        val episode = episodeService.createEpisodeFromPipelineResult(podcast, result)

        coVerify { ttsPipeline.generateForExistingEpisode(any(), podcast) }
        verify { episodeArticleRepository.insertIgnore(5L, 10L, null, null) }
    }

    @Test
    fun `a retry resuming after the audio exists keeps it and does not synthesize again`() = runTest {
        val audio = java.nio.file.Files.createTempFile("episode", ".mp3")
        try {
            val resuming = Episode(
                id = 5L, podcastId = "p1", generatedAt = "2026-10-01T06:00:00Z", scriptText = "Script",
                status = EpisodeStatus.GENERATING, audioFilePath = audio.toString(), durationSeconds = 60
            )
            every { episodeRepository.findById(5L) } returns java.util.Optional.of(resuming)
            every { episodeRepository.save(any()) } answers { firstArg() }
            every { episodeArticleRepository.findByEpisodeId(5L) } returns emptyList()
            every { podcastRepository.findById(podcast.id) } returns java.util.Optional.of(podcast)
            every { podcastRepository.save(any()) } answers { firstArg() }
            setupRecapMocks(podcast)

            val result = episodeService.finalizeEpisode(resuming, podcast)

            coVerify(exactly = 0) { ttsPipeline.generateForExistingEpisode(any(), any()) }
            assertEquals(EpisodeStatus.GENERATED, result.status)
            assertEquals(audio.toString(), result.audioFilePath)
        } finally {
            java.nio.file.Files.deleteIfExists(audio)
        }
    }

    @Test
    fun `saves episode-article links for all processed articles`() = runTest {
        val reviewPodcast = podcast.copy(requireReview = true)
        val result = PipelineResult(
            script = "Script", filterModel = "filter", composeModel = "compose",
            processedArticleIds = listOf(10L, 20L, 30L)
        )
        every { episodeRepository.save(any()) } answers { firstArg<Episode>().copy(id = 7) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(reviewPodcast)

        episodeService.createEpisodeFromPipelineResult(reviewPodcast, result)

        verify(exactly = 3) { episodeArticleRepository.insertIgnore(any(), any(), any(), any()) }
        verify { episodeArticleRepository.insertIgnore(7L, 10L, null, null) }
        verify { episodeArticleRepository.insertIgnore(7L, 20L, null, null) }
        verify { episodeArticleRepository.insertIgnore(7L, 30L, null, null) }
    }

    @Test
    fun `generates and stores recap`() = runTest {
        val reviewPodcast = podcast.copy(requireReview = true)
        val result = PipelineResult(
            script = "Script", filterModel = "filter", composeModel = "compose",
            llmInputTokens = 1000, llmOutputTokens = 500
        )
        every { episodeRepository.save(any()) } answers { firstArg<Episode>().copy(id = 5) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(reviewPodcast)

        episodeService.createEpisodeFromPipelineResult(reviewPodcast, result)

        verify { episodeRepository.save(match { it.recap == "Recap text." }) }
    }

    @Test
    fun `recap failure does not block episode creation`() = runTest {
        val reviewPodcast = podcast.copy(requireReview = true)
        val result = PipelineResult(script = "Script", filterModel = "filter", composeModel = "compose")
        every { episodeRepository.save(any()) } answers { firstArg<Episode>().copy(id = 5) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        every { modelResolver.resolve(any(), PipelineStage.FILTER) } returns filterModelDef
        coEvery { episodeRecapGenerator.generate(any(), reviewPodcast, filterModelDef, any(), 5L) } throws RuntimeException("LLM error")

        episodeService.createEpisodeFromPipelineResult(reviewPodcast, result)

        verify { podcastRepository.save(match { it.lastGeneratedAt != null }) }
    }

    @Test
    fun `updates lastGeneratedAt on podcast`() = runTest {
        val reviewPodcast = podcast.copy(requireReview = true)
        val result = PipelineResult(script = "Script", filterModel = "filter", composeModel = "compose")
        every { episodeRepository.save(any()) } answers { firstArg<Episode>().copy(id = 5) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(reviewPodcast)

        episodeService.createEpisodeFromPipelineResult(reviewPodcast, result)

        verify { podcastRepository.save(match { it.lastGeneratedAt != null }) }
    }

    @Test
    fun `marks articles as processed after linking`() = runTest {
        val reviewPodcast = podcast.copy(requireReview = true)
        val result = PipelineResult(
            script = "Script", filterModel = "filter", composeModel = "compose",
            processedArticleIds = listOf(10L, 20L)
        )
        val article1 = Article(id = 10L, sourceId = "src-1", title = "A1", body = "body", url = "https://example.com/1", contentHash = "h1")
        val article2 = Article(id = 20L, sourceId = "src-1", title = "A2", body = "body", url = "https://example.com/2", contentHash = "h2")
        every { episodeRepository.save(any()) } answers { firstArg<Episode>().copy(id = 5) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        every { articleRepository.findById(10L) } returns Optional.of(article1)
        every { articleRepository.findById(20L) } returns Optional.of(article2)
        every { articleRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(reviewPodcast)

        episodeService.createEpisodeFromPipelineResult(reviewPodcast, result)

        verify { articleRepository.save(match { it.id == 10L && it.isProcessed }) }
        verify { articleRepository.save(match { it.id == 20L && it.isProcessed }) }
    }

    @Test
    fun `saves topic order when topicOrder is present in pipeline result`() = runTest {
        val reviewPodcast = podcast.copy(requireReview = true)
        val result = PipelineResult(
            script = "Script", filterModel = "filter", composeModel = "compose",
            processedArticleIds = listOf(10L, 20L, 30L),
            articleTopics = mapOf(10L to "AI Safety", 20L to "New Releases", 30L to "AI Safety"),
            topicOrder = listOf("New Releases", "AI Safety")
        )
        every { episodeRepository.save(any()) } answers { firstArg<Episode>().copy(id = 5) }
        every { podcastRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(reviewPodcast)

        episodeService.createEpisodeFromPipelineResult(reviewPodcast, result)

        verify { episodeArticleRepository.insertIgnore(5L, 10L, "AI Safety", 1) }
        verify { episodeArticleRepository.insertIgnore(5L, 20L, "New Releases", 0) }
        verify { episodeArticleRepository.insertIgnore(5L, 30L, "AI Safety", 1) }
    }

    // --- discardAndResetArticles tests ---

    @Test
    fun `discardAndResetArticles resets non-aggregated articles`() {
        val episode = Episode(id = 1L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.PENDING_REVIEW)
        val article1 = Article(id = 10L, sourceId = "src-1", title = "A1", body = "body", url = "https://example.com/1", contentHash = "h1", isProcessed = true)
        val article2 = Article(id = 20L, sourceId = "src-1", title = "A2", body = "body", url = "https://example.com/2", contentHash = "h2", isProcessed = true)
        val links = listOf(
            EpisodeArticle(id = 1L, episodeId = 1L, articleId = 10L),
            EpisodeArticle(id = 2L, episodeId = 1L, articleId = 20L)
        )

        every { episodeRepository.findById(1L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { episodeArticleRepository.findByEpisodeId(1L) } returns links
        every { articleRepository.findById(10L) } returns Optional.of(article1)
        every { articleRepository.findById(20L) } returns Optional.of(article2)
        every { articleRepository.save(any()) } answers { firstArg() }
        every { postArticleRepository.countByArticleId(10L) } returns 1L
        every { postArticleRepository.countByArticleId(20L) } returns 0L
        every { podcastRepository.findById("p1") } returns Optional.of(podcast)
        every { podcastRepository.save(any()) } answers { firstArg() }

        episodeService.discardAndResetArticles(episode, "p1")

        verify { episodeRepository.save(match { it.status == EpisodeStatus.DISCARDED }) }
        verify { articleRepository.save(match { it.id == 10L && !it.isProcessed }) }
        verify { articleRepository.save(match { it.id == 20L && !it.isProcessed }) }
        verify(exactly = 0) { postArticleRepository.deleteByArticleId(any()) }
        verify(exactly = 0) { articleRepository.deleteById(any<Long>()) }
    }

    @Test
    fun `discardAndResetArticles deletes aggregated articles and unlinks posts`() {
        val episode = Episode(id = 1L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.PENDING_REVIEW)
        val aggregatedArticle = Article(id = 30L, sourceId = "src-1", title = "Posts from @user", body = "body", url = "https://nitter.net/user", contentHash = "h3", isProcessed = true)
        val links = listOf(EpisodeArticle(id = 1L, episodeId = 1L, articleId = 30L))

        every { episodeRepository.findById(1L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { episodeArticleRepository.findByEpisodeId(1L) } returns links
        every { articleRepository.findById(30L) } returns Optional.of(aggregatedArticle)
        every { postArticleRepository.countByArticleId(30L) } returns 5L
        justRun { postArticleRepository.deleteByArticleId(30L) }
        justRun { articleRepository.deleteById(30L) }

        episodeService.discardAndResetArticles(episode, "p1")

        verify { episodeRepository.save(match { it.status == EpisodeStatus.DISCARDED }) }
        verify { postArticleRepository.deleteByArticleId(30L) }
        verify { articleRepository.deleteById(30L) }
        verify(exactly = 0) { articleRepository.save(any()) }
    }

    @Test
    fun `discardAndResetArticles handles mixed article types`() {
        val episode = Episode(id = 1L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.PENDING_REVIEW)
        val regularArticle = Article(id = 10L, sourceId = "src-1", title = "A1", body = "body", url = "https://example.com/1", contentHash = "h1", isProcessed = true)
        val aggregatedArticle = Article(id = 30L, sourceId = "src-2", title = "Posts from @user", body = "body", url = "https://nitter.net/user", contentHash = "h3", isProcessed = true)
        val links = listOf(
            EpisodeArticle(id = 1L, episodeId = 1L, articleId = 10L),
            EpisodeArticle(id = 2L, episodeId = 1L, articleId = 30L)
        )

        every { episodeRepository.findById(1L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { episodeArticleRepository.findByEpisodeId(1L) } returns links
        every { articleRepository.findById(10L) } returns Optional.of(regularArticle)
        every { articleRepository.findById(30L) } returns Optional.of(aggregatedArticle)
        every { articleRepository.save(any()) } answers { firstArg() }
        every { postArticleRepository.countByArticleId(10L) } returns 1L
        every { postArticleRepository.countByArticleId(30L) } returns 4L
        justRun { postArticleRepository.deleteByArticleId(30L) }
        justRun { articleRepository.deleteById(30L) }
        every { podcastRepository.findById("p1") } returns Optional.of(podcast)
        every { podcastRepository.save(any()) } answers { firstArg() }

        episodeService.discardAndResetArticles(episode, "p1")

        verify { episodeRepository.save(match { it.status == EpisodeStatus.DISCARDED }) }
        verify { articleRepository.save(match { it.id == 10L && !it.isProcessed }) }
        verify { postArticleRepository.deleteByArticleId(30L) }
        verify { articleRepository.deleteById(30L) }
    }

    @Test
    fun `discardAndResetArticles handles no linked articles`() {
        val episode = Episode(id = 1L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.PENDING_REVIEW)

        every { episodeRepository.findById(1L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { episodeArticleRepository.findByEpisodeId(1L) } returns emptyList()

        episodeService.discardAndResetArticles(episode, "p1")

        verify { episodeRepository.save(match { it.status == EpisodeStatus.DISCARDED }) }
        verify(exactly = 0) { articleRepository.save(any()) }
    }

    @Test
    fun `discardAndResetArticles skips articles linked to published episodes`() {
        val episode = Episode(id = 1L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.PENDING_REVIEW)
        val publishedArticle = Article(id = 10L, sourceId = "src-1", title = "A1", body = "body", url = "https://example.com/1", contentHash = "h1", isProcessed = true)
        val resettableArticle = Article(id = 20L, sourceId = "src-1", title = "A2", body = "body", url = "https://example.com/2", contentHash = "h2", isProcessed = true)
        val links = listOf(
            EpisodeArticle(id = 1L, episodeId = 1L, articleId = 10L),
            EpisodeArticle(id = 2L, episodeId = 1L, articleId = 20L)
        )

        every { episodeRepository.findById(1L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { episodeArticleRepository.findByEpisodeId(1L) } returns links
        every { articleRepository.findById(10L) } returns Optional.of(publishedArticle)
        every { articleRepository.findById(20L) } returns Optional.of(resettableArticle)
        every { articleRepository.save(any()) } answers { firstArg() }
        every { articleEligibilityService.canResetArticle(10L) } returns false
        every { articleEligibilityService.canResetArticle(20L) } returns true
        every { postArticleRepository.countByArticleId(20L) } returns 0L
        every { podcastRepository.findById("p1") } returns Optional.of(podcast)
        every { podcastRepository.save(any()) } answers { firstArg() }

        episodeService.discardAndResetArticles(episode, "p1")

        verify { episodeRepository.save(match { it.status == EpisodeStatus.DISCARDED }) }
        verify(exactly = 0) { postArticleRepository.countByArticleId(10L) }
        verify { articleRepository.save(match { it.id == 20L && !it.isProcessed }) }
        verify(exactly = 1) { articleRepository.save(any()) }
    }

    @Test
    fun `discardAndResetArticles skips aggregated article deletion when linked to published episode`() {
        val episode = Episode(id = 1L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.PENDING_REVIEW)
        val aggregatedArticle = Article(id = 30L, sourceId = "src-1", title = "Posts from @user", body = "body", url = "https://nitter.net/user", contentHash = "h3", isProcessed = true)
        val links = listOf(EpisodeArticle(id = 1L, episodeId = 1L, articleId = 30L))

        every { episodeRepository.findById(1L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { episodeArticleRepository.findByEpisodeId(1L) } returns links
        every { articleRepository.findById(30L) } returns Optional.of(aggregatedArticle)
        every { articleEligibilityService.canResetArticle(30L) } returns false

        episodeService.discardAndResetArticles(episode, "p1")

        verify { episodeRepository.save(match { it.status == EpisodeStatus.DISCARDED }) }
        verify(exactly = 0) { postArticleRepository.deleteByArticleId(any()) }
        verify(exactly = 0) { articleRepository.deleteById(any<Long>()) }
        verify(exactly = 0) { articleRepository.save(any()) }
    }

    @Test
    fun `discardAndResetArticles leaves lastGeneratedAt alone`() {
        // Whether a slot is served now follows from the episodes, so a discard has nothing to roll back.
        val episode = Episode(id = 3L, podcastId = "p1", generatedAt = "2026-03-18T15:00:00Z", scriptText = "Script", status = EpisodeStatus.PENDING_REVIEW)
        val article = Article(id = 10L, sourceId = "src-1", title = "A1", body = "body", url = "https://example.com/1", contentHash = "h1", isProcessed = true, publishedAt = "2026-03-18T12:00:00Z")

        every { episodeRepository.findById(3L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { episodeArticleRepository.findByEpisodeId(3L) } returns listOf(EpisodeArticle(id = 1L, episodeId = 3L, articleId = 10L))
        every { articleRepository.findById(10L) } returns Optional.of(article)
        every { articleRepository.save(any()) } answers { firstArg() }
        every { postArticleRepository.countByArticleId(10L) } returns 0L

        episodeService.discardAndResetArticles(episode, "p1")

        verify(exactly = 0) { podcastRepository.save(any()) }
    }

    // --- saveDedupResults tests ---

    @Test
    fun `saveDedupResults saves episode-article links with topics`() {
        val episode = Episode(id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "", status = EpisodeStatus.GENERATING)
        val article1 = Article(id = 10L, sourceId = "s1", title = "A1", body = "body", url = "https://example.com/1", contentHash = "h1", relevanceScore = 8)
        val article2 = Article(id = 20L, sourceId = "s1", title = "A2", body = "body", url = "https://example.com/2", contentHash = "h2", relevanceScore = 7)
        val dedupResult = DedupStageResult(
            filteredArticles = listOf(
                FilteredArticle(article1, topic = "AI Safety"),
                FilteredArticle(article2, topic = "New Releases")
            ),
            filterModel = "anthropic/claude-haiku-4.5",
            dedupModel = "anthropic/claude-sonnet-4.6",
            usage = TokenUsage(200, 100),
            followUpAnnotations = emptyMap(),
            topicLabels = listOf("AI Safety", "New Releases"),
            dedupCostCents = 5,
            dedupCostSource = LlmCostSource.TABLE
        )
        every { episodeRepository.findById(5L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveDedupResults(episode, dedupResult)

        verify { episodeArticleRepository.insertIgnore(5L, 10L, "AI Safety", 0) }
        verify { episodeArticleRepository.insertIgnore(5L, 20L, "New Releases", 1) }
        verify { episodeRepository.save(match { it.filterModel == "anthropic/claude-haiku-4.5" && it.llmInputTokens == 200 && it.llmOutputTokens == 100 }) }
    }

    @Test
    fun `saveDedupResults persists the follow-up context and leaves a new topic null`() {
        val episode = Episode(id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "", status = EpisodeStatus.GENERATING)
        val continuation = Article(id = 10L, sourceId = "s1", title = "A1", body = "body", url = "https://example.com/1", contentHash = "h1", relevanceScore = 8)
        val fresh = Article(id = 20L, sourceId = "s1", title = "A2", body = "body", url = "https://example.com/2", contentHash = "h2", relevanceScore = 7)
        val dedupResult = DedupStageResult(
            filteredArticles = listOf(
                FilteredArticle(continuation, followUpContext = "Covered the launch two episodes ago", topic = "AI Safety"),
                FilteredArticle(fresh, topic = "New Releases")
            ),
            filterModel = "f", dedupModel = "d", usage = TokenUsage(200, 100),
            followUpAnnotations = mapOf(10L to "Covered the launch two episodes ago"),
            topicLabels = listOf("AI Safety", "New Releases"),
            dedupCostCents = 5, dedupCostSource = LlmCostSource.TABLE
        )
        every { episodeRepository.findById(5L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveDedupResults(episode, dedupResult)

        // A regeneration recomposes from these rows, so the annotation has to survive here.
        verify { episodeArticleRepository.insertIgnore(5L, 10L, "AI Safety", 0, "Covered the launch two episodes ago") }
        verify { episodeArticleRepository.insertIgnore(5L, 20L, "New Releases", 1, null) }
    }

    @Test
    fun `findLinkedArticlesAndTopics returns the persisted follow-up annotations`() {
        val article = Article(id = 10L, sourceId = "s1", title = "A1", body = "body", url = "https://example.com/1", contentHash = "h1")
        every { episodeArticleRepository.findByEpisodeId(5L) } returns listOf(
            EpisodeArticle(id = 1L, episodeId = 5L, articleId = 10L, topic = "T", topicOrder = 0, followUpContext = "Covered before"),
            EpisodeArticle(id = 2L, episodeId = 5L, articleId = 20L, topic = "T2", topicOrder = 1)
        )
        every { articleRepository.findAllById(listOf(10L, 20L)) } returns listOf(article)

        val linked = episodeService.findLinkedArticlesAndTopics(5L)

        assertEquals(mapOf(10L to "Covered before"), linked.followUpAnnotations)
    }

    // --- saveComposeResult tests ---

    @Test
    fun `saveComposeResult saves script and aggregate sums per-stage tokens`() {
        val episode = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "",
            status = EpisodeStatus.GENERATING,
            dedupInputTokens = 200, dedupOutputTokens = 100, dedupCostCents = 5
        )
        val composeResult = ComposeStageResult(
            script = "Today in tech...",
            composeModel = "anthropic/claude-sonnet-4",
            usage = TokenUsage(500, 300),
            topicOrder = listOf("AI Safety"),
            composeCostCents = 10,
            composeCostSource = LlmCostSource.TABLE
        )
        every { episodeRepository.findById(5L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveComposeResult(episode, composeResult)

        verify { episodeRepository.save(match {
            it.scriptText == "Today in tech..." &&
            it.composeModel == "anthropic/claude-sonnet-4" &&
            it.composeInputTokens == 500 &&
            it.composeOutputTokens == 300 &&
            it.composeCostCents == 10 &&
            it.llmInputTokens == 700 &&
            it.llmOutputTokens == 400 &&
            it.llmCostCents == 15
        }) }
    }

    @Test
    fun `saveDedupResults persists per-stage score and dedup triples`() {
        val episode = Episode(id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "", status = EpisodeStatus.GENERATING)
        val article1 = Article(id = 10L, sourceId = "s1", title = "A1", body = "b", url = "https://x/1", contentHash = "h1", llmInputTokens = 400, llmOutputTokens = 80)
        val article2 = Article(id = 20L, sourceId = "s1", title = "A2", body = "b", url = "https://x/2", contentHash = "h2", llmInputTokens = 500, llmOutputTokens = 100)
        val dedupResult = DedupStageResult(
            filteredArticles = listOf(FilteredArticle(article1), FilteredArticle(article2)),
            filterModel = "anthropic/claude-haiku-4.5",
            dedupModel = "anthropic/claude-sonnet-4.6",
            usage = TokenUsage(200, 100),
            followUpAnnotations = emptyMap(),
            topicLabels = emptyList(),
            dedupCostCents = 5,
            dedupCostSource = LlmCostSource.TABLE,
            scoreInputTokens = 900, scoreOutputTokens = 180, scoreCostCents = 3,
            scoreCostSource = LlmCostSource.TABLE
        )
        every { episodeRepository.findById(5L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveDedupResults(episode, dedupResult)

        verify { episodeRepository.save(match {
            it.scoreInputTokens == 900 &&
            it.scoreOutputTokens == 180 &&
            it.scoreCostCents == 3 &&
            it.dedupInputTokens == 200 &&
            it.dedupOutputTokens == 100 &&
            it.dedupCostCents == 5 &&
            it.llmInputTokens == 1100 &&
            it.llmOutputTokens == 280 &&
            it.llmCostCents == 8
        }) }
    }

    @Test
    fun `saveDedupResults persists the per-stage reported cost cents`() {
        val episode = Episode(id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "", status = EpisodeStatus.GENERATING)
        val article = Article(id = 10L, sourceId = "s1", title = "A1", body = "b", url = "https://x/1", contentHash = "h1")
        val dedupResult = DedupStageResult(
            filteredArticles = listOf(FilteredArticle(article)),
            filterModel = "anthropic/claude-haiku-4.5",
            dedupModel = "anthropic/claude-sonnet-4.6",
            usage = TokenUsage(200, 100),
            followUpAnnotations = emptyMap(),
            topicLabels = emptyList(),
            dedupCostCents = 5,
            dedupCostSource = LlmCostSource.API,
            dedupReportedCostCents = 4.62,
            scoreInputTokens = 900, scoreOutputTokens = 180, scoreCostCents = 3,
            scoreCostSource = LlmCostSource.MIXED,
            scoreReportedCostCents = 3.14
        )
        every { episodeRepository.findById(5L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveDedupResults(episode, dedupResult)

        verify { episodeRepository.save(match {
            it.scoreReportedCostCents == 3.14 &&
            it.dedupReportedCostCents == 4.62 &&
            it.composeReportedCostCents == null &&
            it.recapReportedCostCents == null
        }) }
    }

    @Test
    fun `saveDedupResults leaves the reported cost null when nothing was reported`() {
        val episode = Episode(id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "", status = EpisodeStatus.GENERATING)
        val article = Article(id = 10L, sourceId = "s1", title = "A1", body = "b", url = "https://x/1", contentHash = "h1")
        val dedupResult = DedupStageResult(
            filteredArticles = listOf(FilteredArticle(article)),
            filterModel = "anthropic/claude-haiku-4.5",
            dedupModel = "anthropic/claude-sonnet-4.6",
            usage = TokenUsage(200, 100),
            followUpAnnotations = emptyMap(),
            topicLabels = emptyList(),
            dedupCostCents = 5,
            dedupCostSource = LlmCostSource.TABLE,
            scoreCostSource = LlmCostSource.TABLE
        )
        every { episodeRepository.findById(5L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveDedupResults(episode, dedupResult)

        verify { episodeRepository.save(match {
            it.scoreReportedCostCents == null && it.dedupReportedCostCents == null
        }) }
    }

    @Test
    fun `saveComposeResult persists the compose reported cost cents`() {
        val episode = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "",
            status = EpisodeStatus.GENERATING,
            scoreReportedCostCents = 3.14
        )
        val composeResult = ComposeStageResult(
            script = "Today in tech...",
            composeModel = "anthropic/claude-sonnet-4",
            usage = TokenUsage(500, 300),
            topicOrder = listOf("AI Safety"),
            composeCostCents = 10,
            composeCostSource = LlmCostSource.API,
            composeReportedCostCents = 9.81
        )
        every { episodeRepository.findById(5L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveComposeResult(episode, composeResult)

        verify { episodeRepository.save(match {
            it.composeReportedCostCents == 9.81 && it.scoreReportedCostCents == 3.14
        }) }
    }

    // --- resetForRetry tests ---

    @Test
    fun `resetForRetry sets GENERATING status and clears errorMessage`() {
        val failedEpisode = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "Script",
            status = EpisodeStatus.FAILED, errorMessage = "LLM error", pipelineStage = "composing"
        )
        every { episodeRepository.findById(5L) } returns Optional.of(failedEpisode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        val reset = episodeService.resetForRetry(failedEpisode)

        assertEquals(EpisodeStatus.GENERATING, reset.status)
        assertNull(reset.errorMessage)
        assertEquals("Script", reset.scriptText)
        assertEquals("composing", reset.pipelineStage)
    }

    // --- failEpisode tests ---

    @Test
    fun `failEpisode records when the episode failed`() {
        val generatingEpisode = Episode(id = 6L, podcastId = "p1", generatedAt = "now", scriptText = "", status = EpisodeStatus.GENERATING)
        every { episodeRepository.findById(6L) } returns Optional.of(generatingEpisode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { podcastRepository.save(any()) } answers { firstArg() }

        episodeService.failEpisode(podcast, "LLM error", generatingEpisode)

        verify { episodeRepository.save(match { it.status == EpisodeStatus.FAILED && it.failedAt != null }) }
    }

    @Test
    fun `failEpisode preserves pipelineStage`() {
        val generatingEpisode = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "",
            status = EpisodeStatus.GENERATING, pipelineStage = "composing"
        )
        every { episodeRepository.findById(5L) } returns Optional.of(generatingEpisode)
        every { episodeRepository.save(any()) } answers { firstArg() }
        every { podcastRepository.save(any()) } answers { firstArg() }

        episodeService.failEpisode(podcast, "LLM error", generatingEpisode)

        verify { episodeRepository.save(match { it.status == EpisodeStatus.FAILED && it.pipelineStage == "composing" && it.errorMessage == "LLM error" }) }
    }

    @Test
    fun `a failed experiment episode does not move the schedule`() {
        val experiment = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "",
            status = EpisodeStatus.GENERATING, purpose = EpisodePurpose.EXPERIMENT
        )
        every { episodeRepository.findById(5L) } returns Optional.of(experiment)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.failEpisode(podcast, "LLM error", experiment)

        verify(exactly = 0) { podcastRepository.save(any()) }
    }

    // --- finalizeSandboxEpisode tests ---

    @Test
    fun `a sandboxed episode stores its script without audio, publication, consumption or a schedule move`() = runTest {
        val generating = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "",
            status = EpisodeStatus.GENERATING, purpose = EpisodePurpose.EXPERIMENT
        )
        val result = PipelineResult(
            script = "Script", filterModel = "filter", composeModel = "compose",
            processedArticleIds = listOf(10L), composeCostCents = 3
        )
        every { episodeRepository.findById(5L) } returns Optional.of(generating)
        every { episodeRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(podcast)

        val episode = episodeService.finalizeSandboxEpisode(podcast.copy(requirePublishApproval = false), result, generating)

        assertEquals("Script", episode.scriptText)
        assertEquals(3, episode.composeCostCents)
        assertEquals(EpisodeStatus.GENERATED, episode.status)
        assertEquals(false, episode.publishApproved)
        assertEquals("Recap text.", episode.recap, "the epilogue still runs")
        verify { episodeArticleRepository.insertIgnore(5L, 10L, null, null) }
        coVerify(exactly = 0) { ttsPipeline.generateForExistingEpisode(any(), any()) }
        verify(exactly = 0) { articleRepository.save(any()) }
        verify(exactly = 0) { podcastRepository.save(any()) }
        verify(exactly = 0) { eventPublisher.publishEvent(any<Any>()) }
    }

    // --- finalizeGraphSandboxEpisode tests ---

    @Test
    fun `a graph sandbox episode is marked generated without audio, publication, consumption or a schedule move`() = runTest {
        val composed = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "Script",
            status = EpisodeStatus.GENERATING, pipelineStage = "composing", purpose = EpisodePurpose.EXPERIMENT
        )
        every { episodeRepository.findById(5L) } returns Optional.of(composed)
        every { episodeRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(podcast)

        val episode = episodeService.finalizeGraphSandboxEpisode(5L, podcast.copy(requirePublishApproval = false), listOf("Topic A"))

        assertEquals("Script", episode.scriptText)
        assertEquals(EpisodeStatus.GENERATED, episode.status)
        assertEquals(null, episode.pipelineStage)
        assertEquals(false, episode.publishApproved)
        assertEquals("Recap text.", episode.recap, "the epilogue still runs")
        coVerify(exactly = 0) { ttsPipeline.generateForExistingEpisode(any(), any()) }
        verify(exactly = 0) { articleRepository.save(any()) }
        verify(exactly = 0) { podcastRepository.save(any()) }
        verify(exactly = 0) { eventPublisher.publishEvent(any<Any>()) }
    }

    @Test
    fun `a graph sandbox episode that no longer exists fails the finalize`() = runTest {
        every { episodeRepository.findById(5L) } returns Optional.empty()

        assertThrows<IllegalStateException> { episodeService.finalizeGraphSandboxEpisode(5L, podcast, emptyList()) }
    }

    @Test
    fun `a graph sandbox episode awaiting review stops at pending review with its recap`() = runTest {
        val composed = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "Script",
            status = EpisodeStatus.GENERATING, purpose = EpisodePurpose.EXPERIMENT
        )
        every { episodeRepository.findById(5L) } returns Optional.of(composed)
        every { episodeRepository.save(any()) } answers { firstArg() }
        setupRecapMocks(podcast)

        val episode = episodeService.finalizeGraphSandboxEpisode(5L, podcast, listOf("Topic A"), awaitingReview = true)

        assertEquals(EpisodeStatus.PENDING_REVIEW, episode.status)
        assertEquals(false, episode.publishApproved)
        assertEquals("Recap text.", episode.recap)
        coVerify(exactly = 0) { ttsPipeline.generateForExistingEpisode(any(), any()) }
    }

    @Test
    fun `a graph sandbox review ends the episode generated when approved and discarded when rejected`() {
        val pending = Episode(id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.PENDING_REVIEW)
        every { episodeRepository.findById(5L) } returns Optional.of(pending)
        every { episodeRepository.save(any()) } answers { firstArg() }

        assertEquals(EpisodeStatus.GENERATED, episodeService.recordGraphSandboxReview(5L, approved = true).status)
        assertEquals(EpisodeStatus.DISCARDED, episodeService.recordGraphSandboxReview(5L, approved = false).status)
        coVerify(exactly = 0) { ttsPipeline.generateForExistingEpisode(any(), any()) }
    }

    @Test
    fun `a graph sandbox review is rejected for an episode not awaiting review`() {
        val generated = Episode(id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.GENERATED)
        every { episodeRepository.findById(5L) } returns Optional.of(generated)

        assertThrows<IllegalStateException> { episodeService.recordGraphSandboxReview(5L, approved = true) }
        verify(exactly = 0) { episodeRepository.save(any()) }
    }

    @Test
    fun `a graph sandbox run stopping at the review pause puts its episode back at pending review`() {
        val reset = Episode(id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "Script", status = EpisodeStatus.GENERATING)
        every { episodeRepository.findById(5L) } returns Optional.of(reset)
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.markGraphSandboxAwaitingReview(5L)

        verify { episodeRepository.save(match { it.status == EpisodeStatus.PENDING_REVIEW }) }
    }

    @Test
    fun `an experiment episode awaiting review cannot be approved into audio or have its script edited`() {
        val experiment = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "Script",
            status = EpisodeStatus.PENDING_REVIEW, purpose = EpisodePurpose.EXPERIMENT
        )

        assertThrows<EpisodeStatusNotAllowedException> { episodeService.approveAndGenerateAudio(experiment, podcast) }
        assertThrows<EpisodeStatusNotAllowedException> { episodeService.updateScript(experiment, "Edited") }
        verify(exactly = 0) { episodeRepository.save(any()) }
        verify(exactly = 0) { audioGenerationService.generateAudioAsync(any(), any()) }
    }

    @Test
    fun `a failed experiment episode cannot be approved into audio`() {
        val experiment = Episode(
            id = 5L, podcastId = "p1", generatedAt = "now", scriptText = "Script",
            status = EpisodeStatus.FAILED, purpose = EpisodePurpose.EXPERIMENT
        )

        assertThrows<EpisodeStatusNotAllowedException> { episodeService.approveAndGenerateAudio(experiment, podcast) }
        verify(exactly = 0) { audioGenerationService.generateAudioAsync(any(), any()) }
    }

    // --- hasActiveEpisode tests ---

    @Test
    fun `hasActiveEpisode returns true when pending episodes exist`() {
        every { episodeRepository.existsByPodcastIdAndStatusInAndPurposeNotAndFocusIsNull("p1", listOf(EpisodeStatus.GENERATING, EpisodeStatus.PENDING_REVIEW, EpisodeStatus.APPROVED, EpisodeStatus.GENERATING_AUDIO), EpisodePurpose.EXPERIMENT) } returns true

        assertEquals(true, episodeService.hasActiveEpisode("p1"))
    }

    @Test
    fun `hasActiveEpisode returns false when no pending episodes`() {
        every { episodeRepository.existsByPodcastIdAndStatusInAndPurposeNotAndFocusIsNull("p1", listOf(EpisodeStatus.GENERATING, EpisodeStatus.PENDING_REVIEW, EpisodeStatus.APPROVED, EpisodeStatus.GENERATING_AUDIO), EpisodePurpose.EXPERIMENT) } returns false

        assertEquals(false, episodeService.hasActiveEpisode("p1"))
    }

    @Test
    fun `hasActiveEpisode returns true when GENERATING_AUDIO episode exists`() {
        every { episodeRepository.existsByPodcastIdAndStatusInAndPurposeNotAndFocusIsNull("p1", listOf(EpisodeStatus.GENERATING, EpisodeStatus.PENDING_REVIEW, EpisodeStatus.APPROVED, EpisodeStatus.GENERATING_AUDIO), EpisodePurpose.EXPERIMENT) } returns true

        assertEquals(true, episodeService.hasActiveEpisode("p1"))
    }

    // --- saveDedupResults: candidates and the dedup gate ---

    private fun dedupResult(
        filtered: List<FilteredArticle> = emptyList(),
        candidates: List<EpisodeCandidate> = emptyList(),
        gateInput: Int = 0,
        gateCalls: Int = 0,
        gateCostCents: Int = 0,
        gateReported: Double? = null
    ) = DedupStageResult(
        filteredArticles = filtered,
        filterModel = "filter-model",
        dedupModel = "dedup-model",
        usage = TokenUsage(1000, 200),
        followUpAnnotations = emptyMap(),
        topicLabels = emptyList(),
        dedupCostCents = 2,
        dedupCostSource = LlmCostSource.API,
        dedupReportedCostCents = 2.0,
        candidates = candidates,
        scoreInputTokens = 5000,
        scoreOutputTokens = 500,
        scoreCostCents = 4,
        scoreCostSource = LlmCostSource.API,
        scoreReportedCostCents = 4.0,
        dedupGateInputTokens = gateInput,
        dedupGateCalls = gateCalls,
        dedupGateCostCents = gateCostCents,
        dedupGateCostSource = if (gateCalls > 0) LlmCostSource.API else LlmCostSource.UNKNOWN,
        dedupGateReportedCostCents = gateReported
    )

    private fun episodeForDedup() = Episode(
        id = 5, podcastId = "p1", generatedAt = "now", scriptText = "", status = EpisodeStatus.GENERATING
    )

    @Test
    fun `every candidate is recorded beside the episode's article links`() {
        val episode = episodeForDedup()
        val article = Article(
            id = 10, sourceId = "s1", title = "Kept", body = "Body",
            url = "https://example.com/10", contentHash = "h10"
        )
        every { episodeRepository.findByIdOrNull(5L) } returns episode
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveDedupResults(
            episode,
            dedupResult(
                filtered = listOf(FilteredArticle(article)),
                candidates = listOf(
                    EpisodeCandidate(10L, CandidateOutcome.USED),
                    EpisodeCandidate(11L, CandidateOutcome.DROPPED_AS_DUPLICATE)
                )
            )
        )

        verify(exactly = 1) {
            episodeCandidateArticleRepository.insertIgnore(5L, 10L, CandidateOutcome.USED.name)
        }
        verify(exactly = 1) {
            episodeCandidateArticleRepository.insertIgnore(5L, 11L, CandidateOutcome.DROPPED_AS_DUPLICATE.name)
        }
        // Only the kept article becomes episode content; the dropped candidate reaches no reader
        // of the article links.
        verify(exactly = 1) { episodeArticleRepository.insertIgnore(5L, 10L, any(), any(), any()) }
        verify(exactly = 0) { episodeArticleRepository.insertIgnore(5L, 11L, any(), any(), any()) }
    }

    @Test
    fun `a re-run replaces the candidates the previous run recorded`() {
        val episode = episodeForDedup()
        every { episodeRepository.findByIdOrNull(5L) } returns episode
        every { episodeRepository.save(any()) } answers { firstArg() }

        episodeService.saveDedupResults(
            episode, dedupResult(candidates = listOf(EpisodeCandidate(10L, CandidateOutcome.USED)))
        )

        verify { episodeCandidateArticleRepository.deleteByEpisodeId(5L) }
    }

    @Test
    fun `the gate is persisted apart from the clustering call without changing the aggregate`() {
        val episode = episodeForDedup()
        every { episodeRepository.findByIdOrNull(5L) } returns episode
        val saved = mutableListOf<Episode>()
        every { episodeRepository.save(capture(saved)) } answers { firstArg() }

        episodeService.saveDedupResults(
            episode,
            dedupResult(gateInput = 900, gateCalls = 2, gateCostCents = 1, gateReported = 0.07)
        )

        val stored = saved.last()
        assertEquals(900, stored.dedupGateInputTokens)
        assertEquals(2, stored.dedupGateCalls)
        assertEquals(0.07, stored.dedupGateReportedCostCents)
        // The clustering call keeps its own amount, and the aggregate is the sum of the stages.
        assertEquals(2, stored.dedupCostCents)
        assertEquals(5000 + 1000 + 900, stored.llmInputTokens)
        assertEquals(4 + 2 + 1, stored.llmCostCents)
    }

    @Test
    fun `a gate that did not run leaves a fully reported episode reported`() {
        // Its cost source is UNKNOWN, and folding that into the aggregate would turn an episode
        // whose every stage reported a cost into a MIXED one.
        val episode = episodeForDedup()
        every { episodeRepository.findByIdOrNull(5L) } returns episode
        val saved = mutableListOf<Episode>()
        every { episodeRepository.save(capture(saved)) } answers { firstArg() }

        episodeService.saveDedupResults(episode, dedupResult())

        assertEquals(LlmCostSource.API, saved.last().llmCostSource)
        assertEquals(0, saved.last().dedupGateCalls)
    }

    private fun stageTotals(stage: String, unresolvedCalls: Int = 0) =
        com.aisummarypodcast.store.LlmStageTotals(
            stage = stage, calls = 1, inputTokens = 100, outputTokens = 20,
            costUsd = 0.01, unresolvedCalls = unresolvedCalls,
            sources = listOf(com.aisummarypodcast.llm.LlmCostSource.API)
        )

    private fun stagesProjectedFor(
        episodeId: Long,
        totals: List<com.aisummarypodcast.store.LlmStageTotals>,
        attribution: com.aisummarypodcast.store.ScoreAttribution
    ): Set<String> {
        every { llmCallRepository.stageTotalsForEpisode(episodeId) } returns totals
        every { llmCallRepository.scoreAttribution(episodeId) } returns attribution
        return episodeService.costProjection(episodeId).stages.keys
    }

    @Test
    fun `an incomplete scoring log holds back only the score stage`() {
        // The whole point of gating per stage: episode 226 could attribute 151 of its 178
        // candidates, and a gate on the episode would have pushed its dedup stage back onto the
        // column that lost the failed run.
        val projected = stagesProjectedFor(
            episodeId = 226L,
            totals = listOf(stageTotals(CostStage.SCORE), stageTotals(CostStage.DEDUP)),
            attribution = ScoreAttribution(candidates = 178, attributed = 151)
        )

        assertEquals(setOf(CostStage.DEDUP), projected)
    }

    @Test
    fun `a complete scoring log lets the score stage project`() {
        val projected = stagesProjectedFor(
            episodeId = 226L,
            totals = listOf(stageTotals(CostStage.SCORE), stageTotals(CostStage.DEDUP)),
            attribution = ScoreAttribution(candidates = 178, attributed = 178)
        )

        assertEquals(setOf(CostStage.SCORE, CostStage.DEDUP), projected)
    }

    @Test
    fun `a stage holding a request of unknown cost stays on its column`() {
        val projected = stagesProjectedFor(
            episodeId = 226L,
            totals = listOf(stageTotals(CostStage.DEDUP, unresolvedCalls = 1), stageTotals(CostStage.COMPOSE)),
            attribution = ScoreAttribution(candidates = 0, attributed = 0)
        )

        assertEquals(setOf(CostStage.COMPOSE), projected)
    }

    // --- status guards ---

    private fun episodeIn(status: EpisodeStatus) =
        Episode(id = 9L, podcastId = "p1", generatedAt = "2025-01-01T00:00:00Z", scriptText = "s", status = status)

    private fun otherStatuses(vararg allowed: EpisodeStatus) = EpisodeStatus.entries.filter { it !in allowed }

    @Test
    fun `updateScript accepts a PENDING_REVIEW episode`() {
        val episode = episodeIn(EpisodeStatus.PENDING_REVIEW)
        every { episodeRepository.findById(9L) } returns Optional.of(episode)
        every { episodeRepository.save(any()) } answers { firstArg() }

        assertEquals("new", episodeService.updateScript(episode, "new").scriptText)
    }

    @Test
    fun `updateScript rejects every other status`() {
        otherStatuses(EpisodeStatus.PENDING_REVIEW).forEach { status ->
            val error = assertThrows<EpisodeStatusNotAllowedException> { episodeService.updateScript(episodeIn(status), "new") }
            assertEquals("Episode is not in PENDING_REVIEW status", error.message)
        }
        verify(exactly = 0) { episodeRepository.save(any()) }
    }

    @Test
    fun `approveAndGenerateAudio accepts PENDING_REVIEW and FAILED episodes`() {
        listOf(EpisodeStatus.PENDING_REVIEW, EpisodeStatus.FAILED).forEach { status ->
            val episode = episodeIn(status)
            every { episodeRepository.findById(9L) } returns Optional.of(episode)
            every { episodeRepository.save(any()) } answers { firstArg() }

            episodeService.approveAndGenerateAudio(episode, podcast)

            verify { audioGenerationService.generateAudioAsync(9L, "p1") }
        }
    }

    @Test
    fun `approveAndGenerateAudio rejects every other status`() {
        otherStatuses(EpisodeStatus.PENDING_REVIEW, EpisodeStatus.FAILED).forEach { status ->
            val error = assertThrows<EpisodeStatusNotAllowedException> {
                episodeService.approveAndGenerateAudio(episodeIn(status), podcast)
            }
            assertEquals("Episode is not in PENDING_REVIEW or FAILED status", error.message)
        }
        verify(exactly = 0) { episodeRepository.save(any()) }
    }

    @Test
    fun `approveForPublication rejects every status except GENERATED`() {
        otherStatuses(EpisodeStatus.GENERATED).forEach { status ->
            val error = assertThrows<EpisodeStatusNotAllowedException> {
                episodeService.approveForPublication(episodeIn(status), podcast)
            }
            assertEquals("Only GENERATED episodes can be approved for publication", error.message)
        }
        verify(exactly = 0) { episodeRepository.save(any()) }
    }

    @Test
    fun `regenerateAudio accepts a GENERATED episode`() {
        episodeService.regenerateAudio(episodeIn(EpisodeStatus.GENERATED), podcast)

        verify { audioGenerationService.regenerateAudioAsync(9L, "p1") }
    }

    @Test
    fun `regenerateAudio rejects every other status`() {
        otherStatuses(EpisodeStatus.GENERATED).forEach { status ->
            val error = assertThrows<EpisodeStatusNotAllowedException> { episodeService.regenerateAudio(episodeIn(status), podcast) }
            assertEquals("Episode is not in GENERATED status", error.message)
        }
        verify(exactly = 0) { audioGenerationService.regenerateAudioAsync(any(), any()) }
    }
}
