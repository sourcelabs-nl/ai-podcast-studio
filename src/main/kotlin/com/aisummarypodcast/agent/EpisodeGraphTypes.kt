package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.ComposeContext
import com.aisummarypodcast.llm.FilteredArticle
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.podcast.EpisodeWindow
import com.aisummarypodcast.research.PreComposeResearch
import com.aisummarypodcast.store.Episode
import com.aisummarypodcast.store.Podcast
import org.springframework.ai.agent.AgentRunResult
import org.springframework.ai.agent.graph.GraphAgent

/**
 * What a graph run needs that stays the same for the whole run. Nodes capture it rather than pass it
 * along, so it never lands in a checkpoint: a resumed run rebuilds it from the episode.
 */
data class EpisodeGraphContext(
    val podcast: Podcast,
    val episodeId: Long,
    val window: EpisodeWindow,
    val runConfig: RunConfig,
    /** Set for a run that recomposes this episode's article set, as an experiment run does. */
    val sourceEpisodeId: Long? = null
)

/*
 * Values passed between nodes. They hold ids and small values only: the data itself is already in
 * the database, and every value is written into the run's checkpoint after its node completes.
 */

/** The run's input: the episode the run writes to. */
data class GraphRunInput(val episodeId: Long)

/** Articles eligible after aggregate, cost gate and scoring; empty when nothing is left to compose. */
data class SelectedArticles(val episodeId: Long, val articleIds: List<Long>)

/** Whether dedup left anything to compose. Its links are saved on the episode. */
data class DedupedEpisode(val episodeId: Long, val hasArticles: Boolean)

/** What research found for the episode; kept in the checkpoint, so a resumed compose does not research again. */
data class ResearchedEpisode(val episodeId: Long, val research: PreComposeResearch)

/** The articles and context research and compose of one full run share. */
data class ComposeInput(val articles: List<FilteredArticle>, val context: ComposeContext)

/** The compose result is saved on the episode; only the topic order travels on to finalize. */
data class ComposedEpisode(val episodeId: Long, val topicOrder: List<String>)

/** The episode is finalized; with [awaitingReview] the run pauses for a reviewer next. */
data class FinalizedEpisode(val episodeId: Long, val awaitingReview: Boolean)

/** What the paused run hands the reviewer. */
data class ReviewRequest(val episodeId: Long)

/** The reviewer's answer, which resumes a paused run. */
data class ReviewDecision(val approved: Boolean)

enum class GraphRunStatus { COMPLETED, NOTHING_TO_COMPOSE, APPROVED, DISCARDED }

data class GraphRunOutput(val episodeId: Long, val status: GraphRunStatus)

/** How a graph run ended. A failed run keeps its checkpoint and its episode is marked failed. */
sealed interface GraphRunResult {
    data class Finished(val output: GraphRunOutput) : GraphRunResult
    data class Failed(val episodeId: Long, val errorMessage: String?) : GraphRunResult

    /** The run paused after finalize; [EpisodeGraphRunner.review] resumes it. */
    data class AwaitingReview(val episodeId: Long) : GraphRunResult
}

/** How a validated run calls the agent: start, or resume with an answer. */
typealias GraphCall = (GraphAgent<GraphRunInput, GraphRunOutput>) -> AgentRunResult<GraphRunOutput>

/** A validated graph run, ready to execute now or in the background. */
class PreparedGraphRun(val context: EpisodeGraphContext, val episode: Episode, val call: GraphCall)
