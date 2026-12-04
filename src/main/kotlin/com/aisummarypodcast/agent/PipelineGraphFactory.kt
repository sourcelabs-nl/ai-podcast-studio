package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.ComposeContext
import com.aisummarypodcast.llm.FilteredArticle
import com.aisummarypodcast.llm.LlmPipeline
import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.podcast.EpisodeWindowResolver
import com.aisummarypodcast.podcast.PodcastEvent
import com.aisummarypodcast.podcast.ResumePoint
import com.aisummarypodcast.podcast.RunInput
import com.aisummarypodcast.podcast.RunOutcome
import com.aisummarypodcast.podcast.RunPurpose
import com.aisummarypodcast.store.Article
import com.aisummarypodcast.store.ArticleRepository
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.ai.agent.RunIdentification
import org.springframework.ai.agent.checkpoint.CheckpointFeature
import org.springframework.ai.agent.checkpoint.CheckpointStore
import org.springframework.ai.agent.graph.GraphAgent
import org.springframework.ai.agent.graph.graphAgent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component

/**
 * Builds the graph of one pipeline run (see [com.aisummarypodcast.podcast.PipelineRunner]). One
 * graph covers every route; the start edges pick the first step from the run's spec:
 *
 * - `select-window` (scored window) then `dedup`, or `select-focus` (focus window),
 * - `load-linked` (a retry at compose, or a feedback recompose), `load-article-set` (a regeneration
 *   or an experiment), then `research` and `compose`,
 * - then one outcome step: `deliver`, `rewrite-for-review` or `sandbox`,
 * - or `finalize-existing` alone, for a retry after compose.
 *
 * Every step saves its result on the episode before it returns, and the agent checkpoints after
 * each step, so a run that fails resumes after the last completed one. The step that was running
 * runs again, so every step is idempotent: scoring skips scored articles, dedup links are inserted
 * with insert-or-ignore, and compose overwrites the script. Research is its own step, so a crash
 * during compose does not research again.
 *
 * Stages are suspend functions and graph nodes are not, so each node blocks on its stage. The
 * caller runs the agent on an I/O thread.
 */
@Component
class PipelineGraphFactory(
    private val llmPipeline: LlmPipeline,
    private val episodeService: EpisodeService,
    private val episodeWindowResolver: EpisodeWindowResolver,
    private val articleRepository: ArticleRepository,
    private val eventPublisher: ApplicationEventPublisher,
    private val checkpointStore: CheckpointStore
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** A preview: the stages of a run without an episode, so without a checkpoint. */
    fun buildPreview(context: PipelineGraphContext): GraphAgent<PipelineRunInput, PreviewOutput> = graphAgent {
        val input = context.spec.input as? RunInput.Window
            ?: throw IllegalArgumentException("A transient run selects from a window, not ${context.spec.input}")
        val preview = node<PipelineRunInput, PreviewOutput>("preview") {
            PreviewOutput(runBlocking { llmPipeline.preview(context.spec.podcast, context.runConfig, input.window, context.onProgress) })
        }
        start then preview then end
    }

    fun build(context: PipelineGraphContext): GraphAgent<PipelineRunInput, PipelineRunOutput> = graphAgent {
        enable(CheckpointFeature(checkpointStore))
        val spec = context.spec
        val podcast = spec.podcast
        val isRetry = spec.purpose == RunPurpose.RETRY

        val selectWindow = node<PipelineRunInput, WindowSelection>("select-window") { input ->
            val eligible = runBlocking {
                llmPipeline.aggregateScoreAndFilter(
                    podcast, context.runConfig, windowOf(context), input.episodeId, onProgress = context.onProgress
                )
            }
            WindowSelection(input.episodeId, eligible.orEmpty().mapNotNull { it.id })
        }

        val dedup = node<WindowSelection, DedupOutcome>("dedup") { selected ->
            val result = runBlocking {
                llmPipeline.dedup(
                    loadInOrder(selected.articleIds), podcast, context.runConfig, selected.episodeId,
                    onProgress = context.onProgress
                )
            }
            if (result != null) {
                episodeService.saveDedupResults(context.episode, result)
                if (!isRetry) stageEvent(context, "dedup_saved", mapOf("articleCount" to result.filteredArticles.size))
            }
            DedupOutcome(selected.episodeId, result?.filteredArticles.orEmpty().mapNotNull { it.article.id })
        }

        val selectFocus = node<PipelineRunInput, ArticlesToCompose>("select-focus") { input ->
            val focus = focusOf(context)
            val selection = runBlocking {
                llmPipeline.selectForFocus(podcast, context.runConfig, focus.window, focus.text, input.episodeId, context.onProgress)
            }
            episodeService.saveFocusSelection(context.episode, selection)
            ArticlesToCompose(input.episodeId, ComposeSource.FOCUS, selection.articles.map { FocusScore.of(it.article) })
        }

        // A focus episode's linked set is scored against the focus again: its focus scores were
        // never persisted, and the LLM cache replays what the first run paid for.
        val loadLinked = node<PipelineRunInput, ArticlesToCompose>("load-linked") { input ->
            val focus = spec.input as? RunInput.Focus ?: return@node ArticlesToCompose(input.episodeId, ComposeSource.LINKED)
            val linked = episodeService.findLinkedArticlesAndTopics(input.episodeId).articles
            val selection = runBlocking {
                llmPipeline.scoreForFocus(podcast, context.runConfig, linked, focus.text, input.episodeId, context.onProgress)
            }
            ArticlesToCompose(input.episodeId, ComposeSource.FOCUS, selection.articles.map { FocusScore.of(it.article) })
        }

        val loadArticleSet = node<PipelineRunInput, ArticlesToCompose>("load-article-set") { input ->
            articleSetOf(context)
            ArticlesToCompose(input.episodeId, ComposeSource.ARTICLE_SET)
        }

        val research = node<ArticlesToCompose, ResearchedArticles>("research") { toCompose ->
            val composeInput = composeInputOf(context, toCompose)
            ResearchedArticles(toCompose, runBlocking { llmPipeline.researchForCompose(composeInput.articles, podcast, composeInput.context) })
        }

        val compose = node<ResearchedArticles, ComposedScript>("compose") { researched ->
            compose(context, researched)
        }

        val deliver = node<ComposedScript, PipelineRunOutput>("deliver") { composed ->
            val outcome = spec.outcome as? RunOutcome.Deliver
                ?: throw IllegalArgumentException("A delivered run has the Deliver outcome, not ${spec.outcome}")
            context.finished = runBlocking {
                val articleSetResult = composed.articleSetResult
                if (articleSetResult != null) {
                    episodeService.createEpisodeFromPipelineResult(
                        podcast, articleSetResult,
                        generatingEpisode = context.episode,
                        overrideGeneratedAt = outcome.generatedAt,
                        updateLastGenerated = outcome.updateLastGenerated
                    )
                } else {
                    episodeService.finalizeEpisode(context.episode, podcast, composed.topicOrder, outcome.updateLastGenerated)
                }
            }
            PipelineRunOutput(composed.episodeId, PipelineRunStatus.COMPLETED)
        }

        val sandbox = node<ComposedScript, PipelineRunOutput>("sandbox") { composed ->
            val result = composed.articleSetResult
                ?: throw IllegalStateException("Only a recomposed article set is sandboxed")
            context.finished = runBlocking { episodeService.finalizeSandboxEpisode(podcast, result, context.episode) }
            PipelineRunOutput(composed.episodeId, PipelineRunStatus.COMPLETED)
        }

        val rewriteForReview = node<ComposedScript, PipelineRunOutput>("rewrite-for-review") { composed ->
            val rewritten = episodeService.findById(composed.episodeId)
                ?: throw IllegalStateException("Episode ${composed.episodeId} no longer exists")
            context.finished = runBlocking { episodeService.runEpilogueForRewrite(rewritten, podcast) }
            eventPublisher.publishEvent(
                PodcastEvent(this, podcast.id, "episode", composed.episodeId, "episode.created", mapOf("episodeNumber" to composed.episodeId))
            )
            log.info("[Pipeline] Recomposed focus episode {} with feedback for podcast '{}' ({})", composed.episodeId, podcast.name, podcast.id)
            PipelineRunOutput(composed.episodeId, PipelineRunStatus.COMPLETED)
        }

        val finalizeExisting = node<PipelineRunInput, PipelineRunOutput>("finalize-existing") { input ->
            val topicLabels = episodeService.findLinkedArticlesAndTopics(input.episodeId).topicLabels
            context.finished = runBlocking { episodeService.finalizeEpisode(context.episode, podcast, topicLabels) }
            PipelineRunOutput(input.episodeId, PipelineRunStatus.COMPLETED)
        }

        val nothingToCompose = node<NothingSelected, PipelineRunOutput>("nothing-to-compose") { nothing ->
            if (isRetry) throw NothingToComposeOnRetryException(nothing.retryFailure)
            episodeService.deleteGeneratingEpisode(nothing.episodeId)
            PipelineRunOutput(nothing.episodeId, PipelineRunStatus.NOTHING_TO_COMPOSE)
        }

        val route = firstStepOf(context)
        edge(start, finalizeExisting) { route == FirstStep.FINALIZE_EXISTING }
        edge(start, selectWindow) { route == FirstStep.SELECT_WINDOW }
        edge(start, selectFocus) { route == FirstStep.SELECT_FOCUS }
        edge(start, loadLinked) { route == FirstStep.LOAD_LINKED }
        edge(start, loadArticleSet) { route == FirstStep.LOAD_ARTICLE_SET }

        transformingEdge(selectWindow, nothingToCompose, { it.articleIds.isEmpty() }) {
            NothingSelected(it.episodeId, "No eligible articles for retry in window ${windowOf(context)}")
        }
        edge(selectWindow, dedup)
        transformingEdge(dedup, nothingToCompose, { it.articleIds.isEmpty() }) {
            NothingSelected(it.episodeId, "All articles filtered as duplicates during retry")
        }
        transformingEdge(dedup, research, { it.articleIds.isNotEmpty() }) {
            ArticlesToCompose(it.episodeId, ComposeSource.DEDUPED, articleIds = it.articleIds)
        }
        selectFocus then research
        loadLinked then research
        loadArticleSet then research
        research then compose

        val outcome = spec.outcome
        edge(compose, sandbox) { outcome is RunOutcome.Sandbox }
        edge(compose, rewriteForReview) { outcome is RunOutcome.Review }
        edge(compose, deliver)

        deliver then end
        sandbox then end
        rewriteForReview then end
        finalizeExisting then end
        nothingToCompose then end
    }

    /**
     * Composes and saves the script. A recomposed article set is not saved here: its outcome step
     * stores it. A feedback recompose rewrites the episode under review with the reviewer's feedback.
     */
    private fun compose(context: PipelineGraphContext, researched: ResearchedArticles): ComposedScript {
        val spec = context.spec
        val podcast = spec.podcast
        val toCompose = researched.toCompose
        val input = composeInputOf(context, toCompose)
        val composeContext = input.context.copy(precomputedResearch = researched.research)
        if (toCompose.source == ComposeSource.ARTICLE_SET) {
            val articleTopics = articleSetOf(context).linked.articleTopics
            val result = runBlocking {
                llmPipeline.recompose(input.articles.map { it.article }, podcast, composeContext, context.onProgress)
            }.copy(articleTopics = articleTopics)
            return ComposedScript(toCompose.episodeId, toCompose.source, result.topicOrder, result)
        }

        val result = runBlocking { llmPipeline.compose(input.articles, podcast, composeContext, context.onProgress) }
        val outcome = spec.outcome
        if (outcome is RunOutcome.Review) {
            episodeService.saveFeedbackRecompose(context.episode, result, outcome.feedback)
        } else {
            episodeService.saveComposeResult(context.episode, result)
        }
        if (toCompose.source == ComposeSource.DEDUPED && spec.purpose != RunPurpose.RETRY) {
            stageEvent(context, "script_saved")
            stageEvent(context, "marking_processed", mapOf("articleCount" to input.articles.size))
            stageEvent(context, "generating_recap")
        }
        return ComposedScript(toCompose.episodeId, toCompose.source, result.topicOrder)
    }

    /** The articles and compose context research and compose of [toCompose] both need. */
    private fun composeInputOf(context: PipelineGraphContext, toCompose: ArticlesToCompose): ComposeInput {
        val spec = context.spec
        val podcast = spec.podcast
        val base = ComposeContext(
            episodeDate = episodeWindowResolver.episodeDateOf(podcast, windowOf(context)),
            episodeId = toCompose.episodeId,
            runConfig = context.runConfig
        )
        return when (toCompose.source) {
            ComposeSource.DEDUPED -> {
                val linked = episodeService.findLinkedArticlesAndTopics(toCompose.episodeId)
                val byId = linked.articles.associateBy { it.id }
                ComposeInput(
                    toCompose.articleIds.mapNotNull { byId[it] }.map {
                        FilteredArticle(it, followUpContext = linked.followUpAnnotations[it.id], topic = linked.articleTopics[it.id])
                    },
                    base.copy(
                        followUpAnnotations = linked.followUpAnnotations,
                        topicLabels = linked.topicLabels,
                        recentFocusEpisodes =
                            if (spec.purpose == RunPurpose.RETRY) emptyList()
                            else episodeService.findRecentFocusEpisodes(podcast.id)
                    )
                )
            }
            ComposeSource.LINKED -> {
                val linked = episodeService.findLinkedArticlesAndTopics(toCompose.episodeId)
                ComposeInput(
                    linked.articles.map { FilteredArticle(it, topic = linked.articleTopics[it.id]) },
                    base.copy(topicLabels = linked.topicLabels)
                )
            }
            ComposeSource.FOCUS -> {
                val byId = loadInOrder(toCompose.focusScores.map { it.articleId }).associateBy { it.id }
                ComposeInput(
                    toCompose.focusScores.mapNotNull { score -> byId[score.articleId]?.let { FilteredArticle(score.applyTo(it)) } },
                    base.copy(focus = focusOf(context).text, extraInstruction = (spec.outcome as? RunOutcome.Review)?.feedback)
                )
            }
            ComposeSource.ARTICLE_SET -> {
                val linked = articleSetOf(context).linked
                ComposeInput(
                    linked.articles.map { FilteredArticle(it, topic = linked.articleTopics[it.id]) },
                    base.copy(
                        followUpAnnotations = linked.followUpAnnotations,
                        topicLabels = linked.topicLabels,
                        articleTopics = linked.articleTopics
                    )
                )
            }
        }
    }

    private fun stageEvent(context: PipelineGraphContext, stage: String, detail: Map<String, Any> = emptyMap()) {
        eventPublisher.publishEvent(
            PodcastEvent(this, context.spec.podcast.id, "episode", context.episodeId, "episode.stage", mapOf("stage" to stage) + detail)
        )
    }

    /**
     * The articles in [ids] order: `findAllById` returns rows in no particular order. An article
     * deleted since selection is left out rather than failing the run.
     */
    private fun loadInOrder(ids: List<Long>): List<Article> {
        val byId = articleRepository.findAllById(ids).associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private fun windowOf(context: PipelineGraphContext) = when (val input = context.spec.input) {
        is RunInput.Window -> input.window
        is RunInput.Focus -> input.window
        is RunInput.ArticleSet -> input.window
    }

    private fun focusOf(context: PipelineGraphContext): RunInput.Focus =
        context.spec.input as? RunInput.Focus
            ?: throw IllegalStateException("Focus articles are composed in a focus run, not ${context.spec.input}")

    private fun articleSetOf(context: PipelineGraphContext): RunInput.ArticleSet =
        context.spec.input as? RunInput.ArticleSet
            ?: throw IllegalStateException("An article set is composed in an article-set run, not ${context.spec.input}")

    private fun firstStepOf(context: PipelineGraphContext): FirstStep {
        val spec = context.spec
        if (spec.resumePoint == ResumePoint.POST_COMPOSE) return FirstStep.FINALIZE_EXISTING
        val full = spec.resumePoint == ResumePoint.FULL_PIPELINE
        return when (spec.input) {
            is RunInput.ArticleSet -> FirstStep.LOAD_ARTICLE_SET
            is RunInput.Focus -> if (full) FirstStep.SELECT_FOCUS else FirstStep.LOAD_LINKED
            is RunInput.Window -> if (full) FirstStep.SELECT_WINDOW else FirstStep.LOAD_LINKED
        }
    }

    companion object {
        /** One run per episode, so the episode id is enough to find a run's checkpoint again. */
        fun runIdentificationOf(episodeId: Long) = RunIdentification("episode-pipeline", "episode-$episodeId")
    }
}
