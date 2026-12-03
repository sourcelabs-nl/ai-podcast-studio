package com.aisummarypodcast.podcast

import com.aisummarypodcast.api.OperationFailedException
import com.aisummarypodcast.config.JudgeMode
import com.aisummarypodcast.eval.EpisodeScoringService
import com.aisummarypodcast.eval.EvaluationRunRecorder
import com.aisummarypodcast.llm.ArticleEligibilityService
import com.aisummarypodcast.llm.ComposeStageResult
import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.llm.CostEstimator
import com.aisummarypodcast.llm.DedupStageResult
import com.aisummarypodcast.llm.LlmCallCost
import com.aisummarypodcast.llm.EpisodeCandidate
import com.aisummarypodcast.llm.EpisodeRecapGenerator
import com.aisummarypodcast.llm.FocusSelection
import com.aisummarypodcast.llm.LlmCostSource
import com.aisummarypodcast.llm.ModelResolver
import com.aisummarypodcast.llm.PipelineResult
import com.aisummarypodcast.llm.PipelineStage
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.llm.RecentFocusEpisode
import com.aisummarypodcast.store.Article
import com.aisummarypodcast.store.ArticleRepository
import com.aisummarypodcast.store.CostStage
import com.aisummarypodcast.store.LlmCallRepository
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.EpisodeArticle
import com.aisummarypodcast.store.EpisodeArticleRepository
import com.aisummarypodcast.store.CandidateOutcome
import com.aisummarypodcast.store.EpisodeCandidateArticleRepository
import com.aisummarypodcast.store.EpisodeRepository
import com.aisummarypodcast.store.EpisodeResearchSource
import com.aisummarypodcast.store.EpisodeResearchSourceRepository
import com.aisummarypodcast.store.EpisodePurpose
import com.aisummarypodcast.store.EpisodeStatus
import com.aisummarypodcast.store.Podcast
import com.aisummarypodcast.store.PodcastRepository
import com.aisummarypodcast.store.PostArticleRepository
import com.aisummarypodcast.tts.TtsPipeline
import jakarta.annotation.PreDestroy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationEventPublisher
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.data.repository.findByIdOrNull
import org.springframework.transaction.annotation.Transactional
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

@Service
class EpisodeService(
    private val episodeRepository: EpisodeRepository,
    private val podcastRepository: PodcastRepository,
    private val ttsPipeline: TtsPipeline,
    private val episodeArticleRepository: EpisodeArticleRepository,
    private val episodeCandidateArticleRepository: EpisodeCandidateArticleRepository,
    private val articleRepository: ArticleRepository,
    private val episodeRecapGenerator: EpisodeRecapGenerator,
    private val modelResolver: ModelResolver,
    private val postArticleRepository: PostArticleRepository,
    private val episodeSourcesGenerator: EpisodeSourcesGenerator,
    private val articleEligibilityService: ArticleEligibilityService,
    private val eventPublisher: ApplicationEventPublisher,
    private val audioGenerationService: AudioGenerationService,
    private val evaluationRunRecorder: EvaluationRunRecorder,
    private val llmCallRepository: LlmCallRepository,
    private val appProperties: AppProperties,
    private val researchSourceRepository: EpisodeResearchSourceRepository,
    private val episodeScoringService: EpisodeScoringService
) {

    private val log = LoggerFactory.getLogger(javaClass)

    // Background judging outlives the call that finished the script, so it gets its own scope.
    private val judgeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @PreDestroy
    fun shutdown() {
        judgeScope.cancel()
    }

    @Transactional
    @EventListener(ApplicationReadyEvent::class)
    fun cleanupStaleGeneratingEpisodes() {
        val stale = episodeRepository.findByStatus(EpisodeStatus.GENERATING) +
            episodeRepository.findByStatus(EpisodeStatus.GENERATING_AUDIO)
        if (stale.isNotEmpty()) {
            log.info("[Startup] Found {} stale GENERATING/GENERATING_AUDIO episodes, marking as FAILED", stale.size)
            for (episode in stale) {
                episodeRepository.save(
                    episode.copy(
                        status = EpisodeStatus.FAILED,
                        errorMessage = "Generation interrupted by application restart",
                        failedAt = Instant.now().toString()
                    )
                )
            }
        }
    }

    @Transactional
    fun createGeneratingEpisode(
        podcast: Podcast,
        window: EpisodeWindow,
        updateLastGenerated: Boolean = true,
        focus: String? = null
    ): Episode {
        val now = Instant.now().toString()
        val episode = episodeRepository.save(
            Episode(
                podcastId = podcast.id,
                generatedAt = now,
                windowStart = window.startIso,
                windowEnd = window.endIso,
                scriptText = "",
                status = EpisodeStatus.GENERATING,
                focus = focus
            )
        )
        // Regeneration of an existing episode must not bump lastGeneratedAt, or the scheduler would
        // treat the cron slot as already satisfied and skip the next scheduled generation. A focus
        // episode never advances the regular schedule either.
        if (updateLastGenerated && focus == null) {
            podcastRepository.save(podcast.copy(lastGeneratedAt = now))
        }
        log.info("[Pipeline] Created GENERATING episode {} for podcast '{}' ({}) covering window {}",
            episode.id, podcast.name, podcast.id, window)
        eventPublisher.publishEvent(
            PodcastEvent(this, podcast.id, "episode", episode.id!!, "episode.generating", emptyMap())
        )
        return episode
    }

    /**
     * Creates the GENERATING placeholder of one experiment run, already marked as an experiment and
     * carrying its [identity]. Unlike [createGeneratingEpisode] it never touches the podcast's
     * schedule and announces nothing: an experiment episode appears in no listing.
     */
    fun createExperimentEpisode(podcast: Podcast, window: EpisodeWindow, identity: ExperimentRunIdentity): Episode =
        episodeRepository.save(
            Episode(
                podcastId = podcast.id,
                generatedAt = Instant.now().toString(),
                windowStart = window.startIso,
                windowEnd = window.endIso,
                scriptText = "",
                status = EpisodeStatus.GENERATING,
                purpose = EpisodePurpose.EXPERIMENT,
                experimentId = identity.experimentId,
                experimentVariant = identity.variant,
                experimentSourceEpisodeId = identity.sourceEpisodeId
            )
        )

    /** Every experiment episode recomposing [sourceEpisodeId]'s article set, in creation order. */
    fun findExperimentEpisodes(sourceEpisodeId: Long): List<Episode> =
        episodeRepository.findByExperimentSourceEpisodeIdOrderByIdAsc(sourceEpisodeId)

    /**
     * Deletes a GENERATING placeholder episode that never produced any content (e.g. when no
     * eligible articles were found). Owns the episode lifecycle so callers don't touch the
     * repository directly (Rule A2). No-op if the episode no longer exists.
     */
    @Transactional
    fun deleteGeneratingEpisode(episodeId: Long) {
        val episode = episodeRepository.findByIdOrNull(episodeId) ?: return
        episodeRepository.delete(episode)
        log.info("[Pipeline] Deleted empty GENERATING episode {}", episodeId)
    }

    /**
     * Records on the episode why its script is being produced and the resolved configuration the run
     * uses, before any stage runs, so a failed run and an in-flight experiment carry both too.
     */
    fun recordRun(episodeId: Long, purpose: EpisodePurpose, runConfigJson: String) {
        val episode = episodeRepository.findByIdOrNull(episodeId) ?: return
        episodeRepository.save(episode.copy(purpose = purpose, runConfigJson = runConfigJson))
    }

    fun updatePipelineStage(episodeId: Long, stage: String) {
        val episode = episodeRepository.findByIdOrNull(episodeId) ?: return
        episodeRepository.save(episode.copy(pipelineStage = stage))
    }

    /**
     * NOT @Transactional: this method runs the slow TTS pipeline and the recap LLM call between its
     * database writes. A transaction would pin a JDBC connection (and a SQLite write lock) for the
     * entire TTS+LLM duration — minutes — starving the connection pool and causing SQLITE_BUSY for
     * other writers. Each write is atomic on its own; the writes are idempotent and the episode is
     * retryable, and persisting the script before TTS is actually desirable so a TTS failure can be
     * resumed without losing the generated script.
     */
    suspend fun createEpisodeFromPipelineResult(
        podcast: Podcast,
        result: PipelineResult,
        generatingEpisode: Episode? = null,
        overrideGeneratedAt: String? = null,
        updateLastGenerated: Boolean = true
    ): Episode {
        val generatedAt = overrideGeneratedAt ?: generatingEpisode?.generatedAt ?: Instant.now().toString()
        val baseEpisode = generatingEpisode?.let {
            episodeRepository.findByIdOrNull(it.id!!) ?: it
        } ?: Episode(
            podcastId = podcast.id,
            generatedAt = generatedAt,
            scriptText = ""
        )

        // A focus episode always stops for review, and neither consumes its articles nor advances the
        // regular schedule: the next regular episode may still select them.
        val isFocusEpisode = baseEpisode.focus != null
        val requireReview = podcast.requireReview || isFocusEpisode

        val withScript = episodeRepository.save(
            withPipelineResult(baseEpisode, result).copy(
                generatedAt = generatedAt,
                pipelineStage = if (requireReview) null else "tts",
                status = if (requireReview) EpisodeStatus.PENDING_REVIEW else EpisodeStatus.GENERATING,
                publishApproved = !podcast.requirePublishApproval
            )
        )

        evaluationRunRecorder.record(withScript, result.provenance)

        val episode = if (requireReview) {
            withScript
        } else {
            ttsPipeline.generateForExistingEpisode(withScript, podcast).let {
                episodeRepository.save(it.copy(pipelineStage = null))
            }
        }

        saveEpisodeArticleLinks(episode, result)
        if (!isFocusEpisode) markArticlesAsProcessed(result.processedArticleIds)
        val finalEpisode = runEpilogue(episode, podcast, result.topicOrder)
        if (updateLastGenerated && !isFocusEpisode) {
            val freshPodcast = podcastRepository.findByIdOrNull(podcast.id)!!
            podcastRepository.save(freshPodcast.copy(lastGeneratedAt = Instant.now().toString()))
        }

        // A notification: a failing listener must not fail an episode that is already complete.
        val eventName = if (requireReview) "episode.created" else "episode.generated"
        try {
            eventPublisher.publishEvent(
                PodcastEvent(this, podcast.id, "episode", finalEpisode.id!!, eventName,
                    mapOf("episodeNumber" to finalEpisode.id))
            )
        } catch (e: Exception) {
            log.warn("Listener failed on {} for episode {}: {}", eventName, finalEpisode.id, e.message)
        }

        return finalEpisode
    }

    /**
     * The Sandbox outcome of an experiment run: the script, its costs and its article links are
     * stored and the epilogue runs, but no audio is generated, the episode is never approved for
     * publication and no event announces it, its articles stay unconsumed and the podcast's schedule
     * does not move.
     *
     * NOT @Transactional, for the same reason as [createEpisodeFromPipelineResult]: the epilogue makes
     * long LLM calls and must not hold the SQLite write lock while it does.
     */
    suspend fun finalizeSandboxEpisode(podcast: Podcast, result: PipelineResult, generatingEpisode: Episode): Episode {
        val base = episodeRepository.findByIdOrNull(generatingEpisode.id!!) ?: generatingEpisode
        val withScript = episodeRepository.save(
            asSandboxGenerated(withPipelineResult(base, result))
        )
        evaluationRunRecorder.record(withScript, result.provenance)
        saveEpisodeArticleLinks(withScript, result)
        log.info("[Pipeline] Sandbox episode {} composed for podcast '{}' ({})", withScript.id, podcast.name, podcast.id)
        return runEpilogue(withScript, podcast, result.topicOrder)
    }

    /**
     * The Sandbox outcome of a graph-orchestrated run, whose stages already saved the dedup links and
     * the compose result on the episode: the episode is marked generated and the epilogue runs. Like
     * [finalizeSandboxEpisode], no audio is generated, the episode is never approved for
     * publication, its articles stay unconsumed and the schedule does not move. No evaluation run is
     * recorded: the graph spike compares orchestration, and its runs are not evaluation runs.
     *
     * With [awaitingReview] the episode stops at `PENDING_REVIEW` instead, as a regular episode of a
     * podcast that requires review does; the graph run pauses until [recordGraphSandboxReview].
     *
     * NOT @Transactional, for the same reason as [finalizeSandboxEpisode].
     */
    suspend fun finalizeGraphSandboxEpisode(
        episodeId: Long,
        podcast: Podcast,
        topicOrder: List<String>,
        awaitingReview: Boolean = false
    ): Episode {
        val episode = episodeRepository.findByIdOrNull(episodeId)
            ?: throw IllegalStateException("Graph sandbox episode $episodeId no longer exists")
        val sandboxed = asSandboxGenerated(episode)
        val finalized = episodeRepository.save(
            if (awaitingReview) sandboxed.copy(status = EpisodeStatus.PENDING_REVIEW) else sandboxed
        )
        log.info("[Pipeline] Graph sandbox episode {} composed for podcast '{}' ({}), {}",
            episodeId, podcast.name, podcast.id, finalized.status)
        return runEpilogue(finalized, podcast, topicOrder)
    }

    /**
     * Records the review of a graph sandbox episode. An approved one ends generated, like every
     * other sandbox episode (`APPROVED` means audio is on its way, and a sandbox episode never gets
     * audio); a rejected one is discarded. Transactional, so two concurrent reviews cannot both pass
     * the status check.
     */
    @Transactional
    fun recordGraphSandboxReview(episodeId: Long, approved: Boolean): Episode {
        val episode = episodeRepository.findByIdOrNull(episodeId)
            ?: throw IllegalStateException("Graph sandbox episode $episodeId no longer exists")
        check(episode.status == EpisodeStatus.PENDING_REVIEW) {
            "Graph sandbox episode $episodeId is ${episode.status}, not awaiting review"
        }
        val status = if (approved) EpisodeStatus.GENERATED else EpisodeStatus.DISCARDED
        log.info("[Pipeline] Graph sandbox episode {} reviewed: {}", episodeId, status)
        return episodeRepository.save(episode.copy(status = status))
    }

    /**
     * Puts a graph sandbox episode back at `PENDING_REVIEW` when its run stops at the review pause,
     * whichever way it got there: finalize already set the status on a first run, but a run resumed
     * after a failure past the pause reaches it again with the episode reset to `GENERATING`.
     */
    fun markGraphSandboxAwaitingReview(episodeId: Long) {
        val episode = episodeRepository.findByIdOrNull(episodeId)
            ?: throw IllegalStateException("Graph sandbox episode $episodeId no longer exists")
        if (episode.status != EpisodeStatus.PENDING_REVIEW) {
            episodeRepository.save(episode.copy(status = EpisodeStatus.PENDING_REVIEW, pipelineStage = null))
        }
    }

    /** A sandbox episode ends generated, never approved for publication. */
    private fun asSandboxGenerated(episode: Episode): Episode =
        episode.copy(status = EpisodeStatus.GENERATED, pipelineStage = null, publishApproved = false)

    private fun withPipelineResult(episode: Episode, result: PipelineResult): Episode =
        episode.copy(
            scriptText = result.script,
            filterModel = result.filterModel,
            dedupModel = result.dedupModel,
            composeModel = result.composeModel,
            llmInputTokens = result.llmInputTokens,
            llmOutputTokens = result.llmOutputTokens,
            llmCostCents = result.llmCostCents,
            llmCostSource = result.llmCostSource,
            researchCalls = result.researchCalls,
            researchCostCents = result.researchCostCents,
            scoreInputTokens = result.scoreInputTokens,
            scoreOutputTokens = result.scoreOutputTokens,
            scoreCostCents = result.scoreCostCents,
            scoreReportedCostCents = result.scoreReportedCostCents,
            dedupInputTokens = result.dedupInputTokens,
            dedupOutputTokens = result.dedupOutputTokens,
            dedupCostCents = result.dedupCostCents,
            dedupReportedCostCents = result.dedupReportedCostCents,
            composeInputTokens = result.composeInputTokens,
            composeOutputTokens = result.composeOutputTokens,
            composeCostCents = result.composeCostCents,
            composeReportedCostCents = result.composeReportedCostCents
        )

    private fun saveEpisodeArticleLinks(episode: Episode, result: PipelineResult) {
        val topicOrderMap = result.topicOrder.withIndex().associate { (index, label) -> label to index }
        for (articleId in result.processedArticleIds) {
            val topic = result.articleTopics[articleId]
            val topicOrder = topic?.let { topicOrderMap[it] }
            episodeArticleRepository.insertIgnore(
                episodeId = episode.id!!,
                articleId = articleId,
                topic = topic,
                topicOrder = topicOrder,
                followUpContext = result.followUpAnnotations[articleId]
            )
        }
    }

    private fun markArticlesAsProcessed(articleIds: List<Long>) {
        for (articleId in articleIds) {
            articleRepository.findByIdOrNull(articleId)?.let { article ->
                articleRepository.save(article.copy(isProcessed = true))
            }
        }
    }

    private fun generateAndStoreShowNotes(episode: Episode): Episode {
        val showNotes = showNotesFor(episode) ?: return episode
        val updated = episodeRepository.save(episode.copy(showNotes = showNotes))
        log.info("[Pipeline] Show notes generated for episode {}", episode.id)
        return updated
    }

    /** A focus episode's show notes open by saying it is a special episode, so listeners can tell it from the regular one. */
    private fun showNotesFor(episode: Episode): String? {
        val recap = episode.recap ?: return null
        return episode.focus?.let { "Special episode: $it. $recap" } ?: recap
    }

    private fun generateSourcesFile(episode: Episode, podcast: Podcast) {
        try {
            val articles = episodeArticleRepository.findArticlesWithTopicsByEpisodeId(episode.id!!)
            episodeSourcesGenerator.generate(episode, podcast, articles)
        } catch (e: Exception) {
            log.warn("Failed to generate sources.html for episode {}: {}", episode.id, e.message)
        }
    }

    private suspend fun generateAndStoreRecap(episode: Episode, podcast: Podcast, topicLabels: List<String> = emptyList()): Episode {
        return try {
            val filterModelDef = modelResolver.resolve(RunConfig.resolve(appProperties, podcast), PipelineStage.FILTER)
            val recapResult = episodeRecapGenerator.generate(episode.scriptText, podcast, filterModelDef, topicLabels, episode.id)
            val withStages = episode.copy(
                recap = recapResult.recap,
                recapInputTokens = recapResult.usage.inputTokens,
                recapOutputTokens = recapResult.usage.outputTokens,
                recapCostCents = recapResult.costCents ?: 0,
                recapReportedCostCents = recapResult.reportedCostCents,
                llmCostSource = LlmCostSource.aggregate(
                    listOfNotNull(episode.llmCostSource, recapResult.costSource)
                )
            )
            val updated = episodeRepository.save(withStages.copy(
                llmInputTokens = withStages.sumStageInputTokens(),
                llmOutputTokens = withStages.sumStageOutputTokens(),
                llmCostCents = withStages.sumStageCostCents()
            ))
            log.info("[Pipeline] Recap generated and stored for episode {} (podcast '{}' ({}))", episode.id, podcast.name, podcast.id)
            // Demote topics the script did not actually discuss to "background" so the feed's
            // "Topics Covered" reflects the episode. Guard on non-empty: an empty set would clear
            // every topic_order (NOT IN () is true in SQLite).
            if (recapResult.coveredTopics.isNotEmpty()) {
                episodeArticleRepository.clearTopicOrderForUncoveredTopics(episode.id!!, recapResult.coveredTopics)
                log.info("[Pipeline] Episode {} covers {} of its candidate topics; others demoted to background", episode.id, recapResult.coveredTopics.size)
            }
            updated
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("[Pipeline] Failed to generate recap for episode {} (podcast '{}' ({})) — continuing without recap: {} {}", episode.id, podcast.name, podcast.id, e.javaClass.simpleName, e.message)
            episode
        }
    }

    @Transactional
    fun saveDedupResults(episode: Episode, dedupResult: DedupStageResult) {
        val topicOrderMap = dedupResult.topicLabels.withIndex().associate { (index, label) -> label to index }
        for (fa in dedupResult.filteredArticles) {
            val topic = fa.topic
            val topicOrder = topic?.let { topicOrderMap[it] }
            episodeArticleRepository.insertIgnore(
                episodeId = episode.id!!,
                articleId = fa.article.id!!,
                topic = topic,
                topicOrder = topicOrder,
                followUpContext = fa.followUpContext
            )
        }
        saveCandidates(episode.id!!, dedupResult.candidates)
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        val withStages = fresh.copy(
            filterModel = dedupResult.filterModel,
            dedupModel = dedupResult.dedupModel,
            scoreInputTokens = dedupResult.scoreInputTokens,
            scoreOutputTokens = dedupResult.scoreOutputTokens,
            scoreCostCents = dedupResult.scoreCostCents,
            scoreReportedCostCents = dedupResult.scoreReportedCostCents,
            dedupInputTokens = dedupResult.usage.inputTokens,
            dedupOutputTokens = dedupResult.usage.outputTokens,
            dedupCostCents = dedupResult.dedupCostCents ?: 0,
            dedupReportedCostCents = dedupResult.dedupReportedCostCents,
            dedupGateInputTokens = dedupResult.dedupGateInputTokens,
            dedupGateOutputTokens = 0,
            dedupGateCostCents = dedupResult.dedupGateCostCents,
            dedupGateCalls = dedupResult.dedupGateCalls,
            dedupGateReportedCostCents = dedupResult.dedupGateReportedCostCents,
            llmCostSource = LlmCostSource.aggregate(
                listOfNotNull(
                    dedupResult.scoreCostSource,
                    dedupResult.dedupCostSource,
                    // Only when the gate ran. A gate that issued nothing resolves to UNKNOWN, and
                    // including that would turn a fully reported episode into MIXED.
                    dedupResult.dedupGateCostSource.takeIf { dedupResult.dedupGateCalls > 0 }
                )
            ),
            composeInputTokens = 0,
            composeOutputTokens = 0,
            composeCostCents = 0,
            composeReportedCostCents = null,
            recapInputTokens = 0,
            recapOutputTokens = 0,
            recapCostCents = 0,
            recapReportedCostCents = null
        )
        episodeRepository.save(withStages.copy(
            llmInputTokens = withStages.sumStageInputTokens(),
            llmOutputTokens = withStages.sumStageOutputTokens(),
            llmCostCents = withStages.sumStageCostCents()
        ))
        log.info("[Pipeline] Saved dedup results for episode {} ({} articles, {} candidates)",
            episode.id, dedupResult.filteredArticles.size, dedupResult.candidates.size)
    }

    /**
     * Records every article that stood as a candidate for this episode with what became of it.
     *
     * Written here rather than beside the article links so a dropped candidate never reaches the
     * readers of those links, and in the same transaction so an episode can never hold links
     * without the candidacy that produced them.
     *
     * A re-run of the dedup stage for the same episode replaces what it recorded before, because
     * the second run's decisions are the ones the episode was left with.
     */
    private fun saveCandidates(episodeId: Long, candidates: List<EpisodeCandidate>) {
        if (candidates.isEmpty()) return
        episodeCandidateArticleRepository.deleteByEpisodeId(episodeId)
        for (candidate in candidates) {
            episodeCandidateArticleRepository.insertIgnore(
                episodeId = episodeId,
                articleId = candidate.articleId,
                outcome = candidate.outcome.name
            )
        }
    }

    /**
     * Persists a focus episode's selection: the article links (no dedup topics, since no dedup ran)
     * and what scoring the candidates against the focus cost.
     */
    @Transactional
    fun saveFocusSelection(episode: Episode, selection: FocusSelection) {
        for (fa in selection.articles) {
            episodeArticleRepository.insertIgnore(
                episodeId = episode.id!!,
                articleId = fa.article.id!!,
                topic = null,
                topicOrder = null,
                followUpContext = null
            )
        }
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        val withStages = fresh.copy(
            filterModel = selection.filterModel,
            scoreInputTokens = selection.scoreInputTokens,
            scoreOutputTokens = selection.scoreOutputTokens,
            scoreCostCents = selection.scoreCostCents,
            scoreReportedCostCents = selection.scoreReportedCostCents,
            llmCostSource = selection.scoreCostSource
        )
        episodeRepository.save(withStages.copy(
            llmInputTokens = withStages.sumStageInputTokens(),
            llmOutputTokens = withStages.sumStageOutputTokens(),
            llmCostCents = withStages.sumStageCostCents()
        ))
        log.info("[Pipeline] Saved focus selection for episode {} ({} articles)", episode.id, selection.articles.size)
    }

    /**
     * Stores the outcome of a feedback recompose on the same focus episode: the new script and its
     * compose cost, and [feedback] as the latest review feedback. The episode stays in review.
     */
    @Transactional
    fun saveFeedbackRecompose(episode: Episode, composeResult: ComposeStageResult, feedback: String): Episode {
        saveComposeResult(episode, composeResult)
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        return episodeRepository.save(
            fresh.copy(reviewFeedback = feedback, status = EpisodeStatus.PENDING_REVIEW, pipelineStage = null)
        )
    }

    /** Marks a focus episode as recomposing, so the review screen shows progress and hides actions. */
    fun markRecomposing(episode: Episode): Episode {
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        return episodeRepository.save(fresh.copy(pipelineStage = "composing"))
    }

    /** Clears the pipeline stage a failed feedback recompose left behind; the previous script stands. */
    fun clearPipelineStage(episodeId: Long) {
        val episode = episodeRepository.findByIdOrNull(episodeId) ?: return
        episodeRepository.save(episode.copy(pipelineStage = null))
    }

    fun findResearchSources(episodeId: Long): List<EpisodeResearchSource> =
        researchSourceRepository.findByEpisodeIdOrderByOrdinal(episodeId)

    /**
     * The focus episodes generated since the podcast's most recent regular episode, oldest first, so
     * the next regular episode can pick their topics up as a follow-up.
     */
    fun findRecentFocusEpisodes(podcastId: String): List<RecentFocusEpisode> {
        val lastRegular = episodeRepository.findRecentGeneratedByPodcastId(podcastId, 1).firstOrNull()?.generatedAt
        val focusEpisodes = if (lastRegular == null) {
            episodeRepository.findByPodcastIdAndStatusAndPurposeNotAndFocusIsNotNullOrderByGeneratedAtAsc(
                podcastId, EpisodeStatus.GENERATED, EpisodePurpose.EXPERIMENT
            )
        } else {
            episodeRepository.findByPodcastIdAndStatusAndPurposeNotAndFocusIsNotNullAndGeneratedAtGreaterThanOrderByGeneratedAtAsc(
                podcastId, EpisodeStatus.GENERATED, EpisodePurpose.EXPERIMENT, lastRegular
            )
        }
        return focusEpisodes.map { RecentFocusEpisode(focus = it.focus!!, generatedAt = it.generatedAt) }
    }

    @Transactional
    fun saveComposeResult(episode: Episode, composeResult: ComposeStageResult) {
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        val withStages = fresh.copy(
            scriptText = composeResult.script,
            composeModel = composeResult.composeModel,
            composeInputTokens = composeResult.usage.inputTokens,
            composeOutputTokens = composeResult.usage.outputTokens,
            composeCostCents = composeResult.composeCostCents ?: 0,
            composeReportedCostCents = composeResult.composeReportedCostCents,
            llmCostSource = LlmCostSource.aggregate(
                listOfNotNull(fresh.llmCostSource, composeResult.composeCostSource)
            ),
            researchCalls = fresh.researchCalls + composeResult.researchCalls,
            researchCostCents = com.aisummarypodcast.llm.CostEstimator.addNullableCosts(fresh.researchCostCents, composeResult.researchCostCents)
        )
        episodeRepository.save(withStages.copy(
            llmInputTokens = withStages.sumStageInputTokens(),
            llmOutputTokens = withStages.sumStageOutputTokens(),
            llmCostCents = withStages.sumStageCostCents()
        ))
        log.info("[Pipeline] Saved compose result for episode {}", episode.id)
    }

    /**
     * NOT @Transactional: like [createEpisodeFromPipelineResult], this runs the slow TTS pipeline and
     * the recap LLM call between its writes. Holding a transaction (and SQLite write lock) across that
     * I/O starves the pool and causes SQLITE_BUSY. Each write is atomic and idempotent, and persisting
     * progress before TTS lets a failed episode resume rather than rolling back.
     */
    suspend fun finalizeEpisode(
        episode: Episode,
        podcast: Podcast,
        topicOrder: List<String> = emptyList(),
        updateLastGenerated: Boolean = true
    ): Episode {
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode

        // Publication approval is independent of the review gate: when required, the episode is
        // created un-approved and must be approved before it can be published.
        val publishApproved = !podcast.requirePublishApproval

        // A focus episode always stops for review, and neither consumes its articles nor advances the
        // regular schedule: the next regular episode may still select them.
        val isFocusEpisode = fresh.focus != null
        val requireReview = podcast.requireReview || isFocusEpisode

        // Set status: PENDING_REVIEW or trigger TTS
        val withStatus = if (requireReview) {
            episodeRepository.save(fresh.copy(status = EpisodeStatus.PENDING_REVIEW, pipelineStage = null, publishApproved = publishApproved))
        } else if (fresh.audioFilePath != null && java.io.File(fresh.audioFilePath).exists()) {
            // A retry resuming after the audio was already produced (a later step failed): keep that
            // audio rather than synthesizing, and paying for, the same script again.
            episodeRepository.save(fresh.copy(status = EpisodeStatus.GENERATED, pipelineStage = null, errorMessage = null, publishApproved = publishApproved))
        } else {
            val generating = episodeRepository.save(fresh.copy(status = EpisodeStatus.GENERATING, pipelineStage = "tts", publishApproved = publishApproved))
            ttsPipeline.generateForExistingEpisode(generating, podcast).let {
                episodeRepository.save(it.copy(pipelineStage = null))
            }
        }

        // Mark articles as processed (idempotent: skip already-processed)
        val linkedArticles = if (isFocusEpisode) emptyList() else episodeArticleRepository.findByEpisodeId(episode.id)
        val articleIds = linkedArticles.map { it.articleId }
        for (articleId in articleIds) {
            articleRepository.findByIdOrNull(articleId)?.let { article ->
                if (!article.isProcessed) {
                    articleRepository.save(article.copy(isProcessed = true))
                }
            }
        }

        // A recap that already exists is kept (a retry resuming at TTS), so only a missing one is generated.
        val finalEpisode = runEpilogue(withStatus, podcast, topicOrder, keepExistingRecap = true)

        if (updateLastGenerated && !isFocusEpisode) {
            val freshPodcast = podcastRepository.findByIdOrNull(podcast.id)!!
            podcastRepository.save(freshPodcast.copy(lastGeneratedAt = Instant.now().toString()))
        }

        // A notification: a failing listener must not fail an episode that is already complete.
        val eventName = if (requireReview) "episode.created" else "episode.generated"
        try {
            eventPublisher.publishEvent(
                PodcastEvent(this, podcast.id, "episode", finalEpisode.id!!, eventName,
                    mapOf("episodeNumber" to finalEpisode.id))
            )
        } catch (e: Exception) {
            log.warn("Listener failed on {} for episode {}: {}", eventName, finalEpisode.id, e.message)
        }

        return finalEpisode
    }

    @Transactional
    fun resetForRetry(episode: Episode): Episode {
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        val reset = episodeRepository.save(
            fresh.copy(
                status = EpisodeStatus.GENERATING,
                errorMessage = null,
                failedAt = null
            )
        )
        log.info("[Pipeline] Reset episode {} for retry", episode.id)
        return reset
    }

    @Transactional
    fun discardOnly(episode: Episode, podcastId: String) {
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        episodeRepository.save(fresh.copy(status = EpisodeStatus.DISCARDED))
        eventPublisher.publishEvent(
            PodcastEvent(this, podcastId, "episode", episode.id!!, "episode.discarded",
                mapOf("episodeNumber" to episode.id))
        )
        log.info("Episode {} discarded (no article reset)", episode.id)
    }

    @Transactional
    fun discardAndResetArticles(episode: Episode, podcastId: String) {
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        episodeRepository.save(fresh.copy(status = EpisodeStatus.DISCARDED))
        eventPublisher.publishEvent(
            PodcastEvent(this, podcastId, "episode", episode.id!!, "episode.discarded",
                mapOf("episodeNumber" to episode.id))
        )

        val linkedArticles = episodeArticleRepository.findByEpisodeId(episode.id!!)
        if (linkedArticles.isEmpty()) {
            log.warn("Episode {} has no episode-article links; cannot reset articles for reprocessing", episode.id)
            return
        }

        var resetCount = 0
        var deletedCount = 0
        var skippedCount = 0
        for (link in linkedArticles) {
            articleRepository.findByIdOrNull(link.articleId)?.let { article ->
                if (!articleEligibilityService.canResetArticle(article.id!!)) {
                    skippedCount++
                    return@let
                }
                val postCount = postArticleRepository.countByArticleId(article.id)
                if (postCount >= 2) {
                    postArticleRepository.deleteByArticleId(article.id)
                    articleRepository.deleteById(article.id)
                    deletedCount++
                } else {
                    articleRepository.save(article.copy(isProcessed = false))
                    resetCount++
                }
            }
        }

        log.info("Episode {} discarded, reset {} articles, deleted {} aggregated articles, skipped {} (linked to published episodes)", episode.id, resetCount, deletedCount, skippedCount)
    }

    fun updateScript(episode: Episode, scriptText: String): Episode {
        if (episode.status != EpisodeStatus.PENDING_REVIEW) {
            throw EpisodeStatusNotAllowedException("Episode is not in PENDING_REVIEW status")
        }
        rejectExperiment(episode)
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        return episodeRepository.save(fresh.copy(scriptText = scriptText))
    }

    /**
     * An experiment episode is never edited, sent to TTS or published through the review flow. A
     * graph sandbox run awaiting review is resumed through its own runner instead.
     */
    private fun rejectExperiment(episode: Episode) {
        if (episode.purpose == EpisodePurpose.EXPERIMENT) {
            throw EpisodeStatusNotAllowedException("Episode ${episode.id} is an experiment and is not reviewed for audio")
        }
    }

    fun approveAndGenerateAudio(episode: Episode, podcast: Podcast) {
        if (episode.status != EpisodeStatus.PENDING_REVIEW && episode.status != EpisodeStatus.FAILED) {
            throw EpisodeStatusNotAllowedException("Episode is not in PENDING_REVIEW or FAILED status")
        }
        rejectExperiment(episode)
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        episodeRepository.save(fresh.copy(status = EpisodeStatus.APPROVED, errorMessage = null))
        log.info("Episode {} approved, triggering async TTS generation", episode.id)
        eventPublisher.publishEvent(
            PodcastEvent(this, podcast.id, "episode", episode.id!!, "episode.approved",
                mapOf("episodeNumber" to episode.id))
        )
        audioGenerationService.generateAudioAsync(episode.id, podcast.id)
    }

    /**
     * Approves an episode for publication. Only meaningful when the podcast requires publication
     * approval; sets [Episode.publishApproved] so the Publish action is allowed.
     */
    fun approveForPublication(episode: Episode, podcast: Podcast): Episode {
        if (episode.status != EpisodeStatus.GENERATED) {
            throw EpisodeStatusNotAllowedException("Only GENERATED episodes can be approved for publication")
        }
        val fresh = episodeRepository.findByIdOrNull(episode.id!!) ?: episode
        val saved = episodeRepository.save(fresh.copy(publishApproved = true))
        log.info("Episode {} approved for publication", episode.id)
        eventPublisher.publishEvent(
            PodcastEvent(this, podcast.id, "episode", episode.id, "episode.publication_approved",
                mapOf("episodeNumber" to episode.id))
        )
        return saved
    }

    @Transactional
    fun failEpisode(podcast: Podcast, errorMessage: String, generatingEpisode: Episode? = null): Episode {
        val episode = if (generatingEpisode != null) {
            val fresh = episodeRepository.findByIdOrNull(generatingEpisode.id!!) ?: generatingEpisode
            episodeRepository.save(
                fresh.copy(
                    status = EpisodeStatus.FAILED,
                    errorMessage = errorMessage,
                    failedAt = Instant.now().toString()
                )
            )
        } else {
            episodeRepository.save(
                Episode(
                    podcastId = podcast.id,
                    generatedAt = Instant.now().toString(),
                    scriptText = "",
                    status = EpisodeStatus.FAILED,
                    errorMessage = errorMessage,
                    failedAt = Instant.now().toString()
                )
            )
        }
        // A failed focus or experiment episode was never part of the regular schedule, so it must not
        // satisfy a slot.
        if (episode.focus == null && episode.purpose != EpisodePurpose.EXPERIMENT) {
            val freshPodcast = podcastRepository.findByIdOrNull(podcast.id)!!
            podcastRepository.save(freshPodcast.copy(lastGeneratedAt = Instant.now().toString()))
        }
        eventPublisher.publishEvent(
            PodcastEvent(this, podcast.id, "episode", episode.id!!, "episode.failed",
                mapOf("episodeNumber" to episode.id, "error" to errorMessage))
        )
        log.info("[Pipeline] Episode {} failed for podcast '{}' ({}): {}", episode.id, podcast.name, podcast.id, errorMessage)
        return episode
    }

    fun regenerateAudio(episode: Episode, podcast: Podcast) {
        if (episode.status != EpisodeStatus.GENERATED) {
            throw EpisodeStatusNotAllowedException("Episode is not in GENERATED status")
        }
        log.info("Episode {} queued for audio regeneration", episode.id)
        audioGenerationService.regenerateAudioAsync(episode.id!!, podcast.id)
    }

    /**
     * NOT @Transactional: this method makes a slow LLM call (recap generation). A transaction here
     * would pin a JDBC connection (and a SQLite write lock) for the LLM's full duration, starving the
     * pool and risking SQLITE_BUSY. Each internal episode save is atomic on its own, and the recap →
     * show-notes → sources steps are independent idempotent updates that are safe to apply separately.
     */
    suspend fun regenerateRecap(episode: Episode, podcast: Podcast): Episode =
        try {
            generateRecapShowNotesAndSources(episode, podcast, linkedTopicLabels(episode))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.error("Failed to regenerate recap for episode {}: {}", episode.id, e.message, e)
            throw OperationFailedException("Failed to regenerate recap: ${e.message}", e)
        }

    /**
     * Runs the epilogue for an episode whose script was rewritten in place (a feedback recompose),
     * deriving the recap's topic labels from the episode's existing article links.
     */
    suspend fun runEpilogueForRewrite(episode: Episode, podcast: Podcast): Episode =
        runEpilogue(episode, podcast, linkedTopicLabels(episode))

    /**
     * The steps that follow a final script, whichever route produced it: the judge is launched in
     * the background, then the recap, show notes and sources file are generated. With
     * [keepExistingRecap], an episode that already carries a recap keeps it.
     */
    private suspend fun runEpilogue(
        episode: Episode,
        podcast: Podcast,
        topicOrder: List<String>,
        keepExistingRecap: Boolean = false
    ): Episode {
        judgeInBackground(episode)
        return if (keepExistingRecap && episode.recap != null) {
            generateShowNotesAndSources(episode, podcast)
        } else {
            generateRecapShowNotesAndSources(episode, podcast, topicOrder)
        }
    }

    private suspend fun generateRecapShowNotesAndSources(episode: Episode, podcast: Podcast, topicOrder: List<String>): Episode =
        generateShowNotesAndSources(generateAndStoreRecap(episode, podcast, topicOrder), podcast)

    private fun generateShowNotesAndSources(episode: Episode, podcast: Podcast): Episode {
        val finalEpisode = generateAndStoreShowNotes(episode)
        generateSourcesFile(finalEpisode, podcast)
        return finalEpisode
    }

    /**
     * The candidate topic labels from the episode's existing links (distinct topics that currently
     * carry a topic_order, in order), so re-running recap recomputes and prunes the discussed set.
     */
    private fun linkedTopicLabels(episode: Episode): List<String> =
        episodeArticleRepository.findByEpisodeId(episode.id!!)
            .filter { it.topicOrder != null && !it.topic.isNullOrBlank() }
            .sortedBy { it.topicOrder }
            .mapNotNull { it.topic }
            .distinct()

    /**
     * Judges the finished script, when the judge is switched on.
     *
     * Launched rather than awaited: the script is already final and deliverable, and nothing on the
     * calling route depends on the score. A judge that fails is logged and the episode stands,
     * because evaluating a script says nothing about whether the script is deliverable.
     */
    private fun judgeInBackground(episode: Episode) {
        if (appProperties.eval.judge.mode == JudgeMode.OFF) return
        judgeScope.launch {
            try {
                episodeScoringService.scoreEpisode(episode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn("[EVAL] Scoring episode {} failed, leaving the episode as it is: {}", episode.id, e.message)
            }
        }
    }

    fun findLinkedArticlesAndTopics(episodeId: Long): LinkedArticlesResult {
        val linkedArticles = episodeArticleRepository.findByEpisodeId(episodeId)
        val articlesById = articleRepository.findAllById(linkedArticles.map { it.articleId }).associateBy { it.id }
        val articles = linkedArticles.mapNotNull { articlesById[it.articleId] }
        val topicLabels = linkedArticles
            .filter { it.topic != null && it.topicOrder != null }
            .sortedBy { it.topicOrder }
            .mapNotNull { it.topic }
            .distinct()
        val articleTopics = linkedArticles
            .filter { it.topic != null }
            .associate { it.articleId to it.topic!! }
        val followUpAnnotations = linkedArticles
            .filter { it.followUpContext != null }
            .associate { it.articleId to it.followUpContext!! }
        return LinkedArticlesResult(articles, topicLabels, articleTopics, followUpAnnotations)
    }

    fun findArticlesForEpisode(episodeId: Long): List<EpisodeArticleResponse> {
        return episodeArticleRepository.findArticlesWithSourcesByEpisodeId(episodeId)
    }

    fun findRawArticlesForEpisode(episodeId: Long): List<Article> {
        return episodeArticleRepository.findRawArticlesByEpisodeId(episodeId)
    }

    fun findArticlesWithTopicsForEpisode(episodeId: Long): List<com.aisummarypodcast.store.TopicGroupedArticle> {
        return episodeArticleRepository.findArticlesWithTopicsByEpisodeId(episodeId)
    }

    /**
     * NOT @Transactional: it only reads rows and writes a file, and a transaction would hold a SQLite
     * connection across that I/O.
     */
    fun regenerateSourcesHtml(episodeId: Long): String? {
        val episode = episodeRepository.findByIdOrNull(episodeId) ?: return null
        val podcast = podcastRepository.findByIdOrNull(episode.podcastId) ?: return null
        val articles = episodeArticleRepository.findArticlesWithTopicsByEpisodeId(episodeId)
        val path = episodeSourcesGenerator.generate(episode, podcast, articles)
        return path?.toString()
    }

    /**
     * NOT @Transactional: this admin batch iterates every episode and generates source files (I/O).
     * A single transaction would pin one connection for the whole loop. Each per-episode save is
     * atomic, and the operation is idempotent, so per-episode independence is preferable to one
     * long-held connection.
     */
    fun regenerateAllShowNotes(): Map<String, Int> {
        val episodes = episodeRepository.findAll()
        var updatedShowNotes = 0
        var generatedSources = 0

        for (episode in episodes) {
            val showNotes = showNotesFor(episode)
            if (showNotes != null && episode.showNotes != showNotes) {
                episodeRepository.save(episode.copy(showNotes = showNotes))
                updatedShowNotes++
            }

            val podcast = podcastRepository.findByIdOrNull(episode.podcastId) ?: continue
            try {
                generateSourcesFile(episode, podcast)
                generatedSources++
            } catch (e: Exception) {
                log.warn("Failed to generate sources.md for episode {}: {}", episode.id, e.message)
            }
        }

        log.info("Regenerated show notes for {} episodes, generated sources.md for {} episodes", updatedShowNotes, generatedSources)
        return mapOf(
            "updatedShowNotes" to updatedShowNotes,
            "generatedSources" to generatedSources,
            "totalEpisodes" to episodes.count()
        )
    }

    fun findById(episodeId: Long): Episode? = episodeRepository.findByIdOrNull(episodeId)

    /**
     * The pipeline stage the podcast's running generation is in, or null when none is running. Read
     * from the stage persisted on the GENERATING episode, so it survives a restart and disappears with
     * an episode that is deleted for having nothing to compose.
     */
    fun activePipelineStage(podcastId: String): String? =
        episodeRepository.findFirstByPodcastIdAndStatusAndPipelineStageIsNotNullOrderByGeneratedAtDescIdDesc(
            podcastId, EpisodeStatus.GENERATING
        )?.pipelineStage

    fun countArticles(episodeId: Long): Int = episodeArticleRepository.countByEpisodeId(episodeId)

    /**
     * Score-stage facts for the cost breakdown: every article the episode scored as a candidate,
     * and the part of that spend accounted for by the ones that did not reach the script.
     *
     * The dropped part is derived here rather than persisted. It is a view of a total that is
     * already stored, and a column whose only job is to agree with a stored sum eventually does not.
     *
     * An episode generated before candidates were recorded has none, and falls back to its linked
     * articles with nothing dropped: what it dropped was never recorded and cannot be recovered.
     */
    fun scoreStageSummary(episodeId: Long): ScoreStageSummary {
        val candidates = episodeCandidateArticleRepository.findByEpisodeId(episodeId)
        if (candidates.isEmpty()) return ScoreStageSummary(calls = countArticles(episodeId))

        val dropped = candidates.filter { it.outcome != CandidateOutcome.USED }
        val droppedArticles = articleRepository.findAllById(dropped.map { it.articleId }).toList()
        val episode = episodeRepository.findByIdOrNull(episodeId)
        val cost = CostEstimator.aggregateStageCost(
            droppedArticles.map {
                LlmCallCost(it.llmInputTokens ?: 0, it.llmOutputTokens ?: 0, it.llmReportedCostUsd)
            },
            findModelCost(episode?.filterModel, appProperties.models)
        )
        return ScoreStageSummary(
            calls = candidates.size,
            droppedCalls = dropped.size,
            droppedCostCents = cost.costCents ?: 0.0
        )
    }

    /**
     * The stages of this episode whose cost may be read from the requests it recorded rather than
     * from its persisted columns.
     *
     * The gate is per stage rather than per episode, because the two kinds of stage lose
     * attributability for unrelated reasons. Dedup, its gate, compose and recap name their episode
     * on the request, so they are accountable as soon as any request of theirs carries a resolved
     * cost. Scoring names only the article, and reaches the episode through its candidates, so it is
     * accountable only when every candidate has a scoring request behind it. Gating the whole
     * episode on the weaker of the two would hold a fully recorded dedup stage hostage to a scoring
     * log that cannot be completed.
     */
    fun costProjection(episodeId: Long): EpisodeCostProjection {
        val scoreIsComplete = llmCallRepository.scoreAttribution(episodeId).isComplete
        val projectable = llmCallRepository.stageTotalsForEpisode(episodeId)
            .filter { it.unresolvedCalls == 0 }
            .filter { it.stage != CostStage.SCORE || scoreIsComplete }
        return EpisodeCostProjection(projectable.associateBy { it.stage })
    }

    fun findByPodcastId(podcastId: String, status: EpisodeStatus? = null): List<Episode> {
        return if (status != null) {
            episodeRepository.findByPodcastIdAndStatusAndPurposeNotOrderByGeneratedAtDescIdDesc(podcastId, status, EpisodePurpose.EXPERIMENT)
        } else {
            episodeRepository.findByPodcastIdAndPurposeNotOrderByGeneratedAtDescIdDesc(podcastId, EpisodePurpose.EXPERIMENT)
        }
    }

    fun findByPodcastIdPaged(
        podcastId: String,
        statuses: Collection<EpisodeStatus>,
        pageable: org.springframework.data.domain.Pageable
    ): org.springframework.data.domain.Page<Episode> =
        if (statuses.isEmpty()) episodeRepository.findByPodcastIdAndPurposeNot(podcastId, EpisodePurpose.EXPERIMENT, pageable)
        else episodeRepository.findByPodcastIdAndStatusInAndPurposeNot(podcastId, statuses, EpisodePurpose.EXPERIMENT, pageable)

    /**
     * Whether an episode of the given kind is in flight for the podcast. Regular and focus episodes
     * are counted apart: a focus episode sits outside the regular schedule and consumes nothing, so
     * one waiting for review must not hold up the scheduled episode, and the other way around. Only
     * one of each kind runs at a time. An experiment episode is neither kind and never blocks a run.
     */
    fun hasActiveEpisode(podcastId: String, focusEpisodes: Boolean = false): Boolean {
        val inFlight = listOf(
            EpisodeStatus.GENERATING, EpisodeStatus.PENDING_REVIEW, EpisodeStatus.APPROVED, EpisodeStatus.GENERATING_AUDIO
        )
        return if (focusEpisodes) {
            episodeRepository.existsByPodcastIdAndStatusInAndPurposeNotAndFocusIsNotNull(podcastId, inFlight, EpisodePurpose.EXPERIMENT)
        } else {
            episodeRepository.existsByPodcastIdAndStatusInAndPurposeNotAndFocusIsNull(podcastId, inFlight, EpisodePurpose.EXPERIMENT)
        }
    }

    /**
     * Deletes episodes for [podcast] generated before [cutoff], removing both the MP3 file and the
     * database row. Returns the number of episodes removed. Owns the data access for the scheduled
     * cleanup so the scheduler stays an entry point (Rule A2).
     */
    @Transactional
    fun cleanupOldEpisodes(podcast: Podcast, cutoff: String): Int {
        val oldEpisodes = episodeRepository.findByPodcastIdAndGeneratedAtLessThan(podcast.id, cutoff)

        for (episode in oldEpisodes) {
            deleteAudioFile(episode)
            episodeRepository.delete(episode)
        }

        if (oldEpisodes.isNotEmpty()) {
            log.info("Cleaned up {} old episodes for podcast {}", oldEpisodes.size, podcast.id)
        }
        return oldEpisodes.size
    }

    private fun deleteAudioFile(episode: Episode) {
        val audioPath = episode.audioFilePath?.let { Path.of(it) } ?: return
        try {
            if (Files.exists(audioPath)) {
                Files.delete(audioPath)
            } else {
                log.warn("MP3 file not found for episode {}: {}", episode.id, audioPath)
            }
        } catch (e: Exception) {
            log.error("Failed to delete MP3 file for episode {}: {}", episode.id, e.message)
        }
    }

}
