package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.ComposeContext
import com.aisummarypodcast.llm.FilteredArticle
import com.aisummarypodcast.llm.LlmPipeline
import com.aisummarypodcast.podcast.EpisodeService
import com.aisummarypodcast.podcast.EpisodeWindowResolver
import com.aisummarypodcast.store.Article
import com.aisummarypodcast.store.ArticleRepository
import kotlinx.coroutines.runBlocking
import org.springframework.ai.agent.checkpoint.CheckpointFeature
import org.springframework.ai.agent.checkpoint.CheckpointStore
import org.springframework.ai.agent.graph.GraphAgent
import org.springframework.ai.agent.graph.graphAgent
import org.springframework.stereotype.Component

/**
 * Builds the graph that orchestrates one episode run: select, dedup, compose, finalize, and for a
 * podcast that requires review, a pause for the reviewer. It is the
 * Spring AI Agent counterpart of [com.aisummarypodcast.podcast.PipelineRunner]'s regular path, and
 * calls the same stage implementations in [LlmPipeline] and [EpisodeService].
 *
 * Every node saves its result on the episode before it returns, and the agent checkpoints after
 * each node, so a run that fails resumes after the last completed stage. A node that runs again on
 * resume must therefore be idempotent: scoring skips scored articles, dedup links are inserted with
 * insert-or-ignore, and compose overwrites the script.
 *
 * The review pause is an interrupt: the run ends with the episode at `PENDING_REVIEW` and its
 * checkpoint kept, and the reviewer's [ReviewDecision] resumes it after finalize, so nothing before
 * the pause runs again.
 *
 * Stages are suspend functions and graph nodes are not, so each node blocks on its stage. The
 * caller runs the agent on an I/O thread.
 */
@Component
class EpisodeGraphAgentFactory(
    private val llmPipeline: LlmPipeline,
    private val agentWebResearch: AgentWebResearch,
    private val agentScriptGenerator: AgentScriptGenerator,
    private val agentJsonAnswerCaller: AgentJsonAnswerCaller,
    private val episodeService: EpisodeService,
    private val episodeWindowResolver: EpisodeWindowResolver,
    private val articleRepository: ArticleRepository,
    private val checkpointStore: CheckpointStore
) {

    fun build(context: EpisodeGraphContext): GraphAgent<GraphRunInput, GraphRunOutput> =
        context.sourceEpisodeId?.let { buildFromSource(context, it) } ?: buildFullRun(context)

    /**
     * Recomposes [sourceEpisodeId]'s article set with the agent steps, and finalizes the episode the
     * way a regular experiment run does, so the two compare on the same articles and the same
     * bookkeeping. One node: there is no earlier stage to resume after.
     */
    private fun buildFromSource(context: EpisodeGraphContext, sourceEpisodeId: Long): GraphAgent<GraphRunInput, GraphRunOutput> = graphAgent {
        enable(CheckpointFeature(checkpointStore))

        val recompose = node<GraphRunInput, GraphRunOutput>("recompose-source") { input ->
            val linked = episodeService.findLinkedArticlesAndTopics(sourceEpisodeId)
            runBlocking {
                val result = llmPipeline.recompose(
                    linked.articles,
                    context.podcast,
                    ComposeContext(
                        followUpAnnotations = linked.followUpAnnotations,
                        topicLabels = linked.topicLabels,
                        articleTopics = linked.articleTopics,
                        episodeDate = episodeWindowResolver.episodeDateOf(context.podcast, context.window),
                        episodeId = input.episodeId,
                        runConfig = context.runConfig,
                        webResearch = agentWebResearch,
                        scriptGenerator = agentScriptGenerator
                    )
                ).copy(articleTopics = linked.articleTopics)
                episodeService.finalizeSandboxEpisode(context.podcast, result, currentEpisode(input.episodeId))
            }
            GraphRunOutput(input.episodeId, GraphRunStatus.COMPLETED)
        }

        start then recompose then end
    }

    private fun buildFullRun(context: EpisodeGraphContext): GraphAgent<GraphRunInput, GraphRunOutput> = graphAgent {
        enable(CheckpointFeature(checkpointStore))

        val select = node<GraphRunInput, SelectedArticles>("select") { input ->
            val eligible = runBlocking {
                llmPipeline.aggregateScoreAndFilter(
                    context.podcast, context.runConfig, context.window, input.episodeId, jsonAnswerCaller = agentJsonAnswerCaller
                )
            }
            SelectedArticles(input.episodeId, eligible.orEmpty().mapNotNull { it.id })
        }

        val dedup = node<SelectedArticles, DedupedEpisode>("dedup") { selected ->
            val eligible = loadInOrder(selected.articleIds)
            val result = runBlocking {
                llmPipeline.dedup(eligible, context.podcast, context.runConfig, selected.episodeId, jsonAnswerCaller = agentJsonAnswerCaller)
            }
            if (result != null) episodeService.saveDedupResults(currentEpisode(selected.episodeId), result)
            DedupedEpisode(selected.episodeId, hasArticles = result != null)
        }

        // Research is its own node, so its checkpoint keeps a crash during compose from researching again.
        val research = node<DedupedEpisode, ResearchedEpisode>("research") { deduped ->
            val input = composeInputOf(context, deduped.episodeId)
            ResearchedEpisode(deduped.episodeId, runBlocking { llmPipeline.researchForCompose(input.articles, context.podcast, input.context) })
        }

        val compose = node<ResearchedEpisode, ComposedEpisode>("compose") { researched ->
            val input = composeInputOf(context, researched.episodeId)
            val result = runBlocking {
                llmPipeline.compose(
                    input.articles, context.podcast,
                    input.context.copy(precomputedResearch = researched.research, scriptGenerator = agentScriptGenerator)
                )
            }
            episodeService.saveComposeResult(currentEpisode(researched.episodeId), result)
            ComposedEpisode(researched.episodeId, result.topicOrder)
        }

        val finalize = node<ComposedEpisode, FinalizedEpisode>("finalize") { composed ->
            val awaitingReview = context.podcast.requireReview
            runBlocking {
                episodeService.finalizeGraphSandboxEpisode(composed.episodeId, context.podcast, composed.topicOrder, awaitingReview)
            }
            FinalizedEpisode(composed.episodeId, awaitingReview)
        }

        val review = interrupt<FinalizedEpisode, ReviewDecision>("review") { ReviewRequest(it.episodeId) }

        val recordReview = node<ReviewDecision, GraphRunOutput>("record-review") { decision ->
            episodeService.recordGraphSandboxReview(context.episodeId, decision.approved)
            GraphRunOutput(context.episodeId, if (decision.approved) GraphRunStatus.APPROVED else GraphRunStatus.DISCARDED)
        }

        val nothingToCompose = node<Long, GraphRunOutput>("nothing-to-compose") { episodeId ->
            episodeService.deleteGeneratingEpisode(episodeId)
            GraphRunOutput(episodeId, GraphRunStatus.NOTHING_TO_COMPOSE)
        }

        start then select
        transformingEdge(select, nothingToCompose, { it.articleIds.isEmpty() }) { it.episodeId }
        edge(select, dedup)
        transformingEdge(dedup, nothingToCompose, { !it.hasArticles }) { it.episodeId }
        edge(dedup, research)
        research then compose then finalize
        transformingEdge(finalize, end, { !it.awaitingReview }) { GraphRunOutput(it.episodeId, GraphRunStatus.COMPLETED) }
        edge(finalize, review)
        review then recordReview then end
        nothingToCompose then end
    }

    /** The episode's linked articles and the compose context of a full run, as research and compose both need them. */
    private fun composeInputOf(context: EpisodeGraphContext, episodeId: Long): ComposeInput {
        val linked = episodeService.findLinkedArticlesAndTopics(episodeId)
        return ComposeInput(
            articles = linked.articles.map { FilteredArticle(it, topic = linked.articleTopics[it.id]) },
            context = ComposeContext(
                followUpAnnotations = linked.followUpAnnotations,
                topicLabels = linked.topicLabels,
                episodeDate = episodeWindowResolver.episodeDateOf(context.podcast, context.window),
                episodeId = episodeId,
                runConfig = context.runConfig,
                webResearch = agentWebResearch
            )
        )
    }

    /**
     * The articles in [ids] order: `findAllById` returns rows in no particular order. An article
     * deleted since selection is left out rather than failing the run, as the regular path does.
     */
    private fun loadInOrder(ids: List<Long>): List<Article> {
        val byId = articleRepository.findAllById(ids).associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private fun currentEpisode(episodeId: Long) =
        episodeService.findById(episodeId)
            ?: throw IllegalStateException("Graph run episode $episodeId no longer exists")
}
