package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.ComposeContext
import com.aisummarypodcast.llm.FilteredArticle
import com.aisummarypodcast.llm.PipelineResult
import com.aisummarypodcast.llm.PreviewResult
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.podcast.RunSpec
import com.aisummarypodcast.research.PreComposeResearch
import com.aisummarypodcast.store.Article
import com.aisummarypodcast.store.Episode

/** A stage progress callback: the stage name and its details. */
typealias ProgressCallback = (stage: String, detail: Map<String, Any>) -> Unit

/**
 * What one pipeline graph run needs that stays the same for the whole run. Nodes capture it rather
 * than pass it along, so it never lands in a checkpoint: a resumed run is built with a fresh one.
 *
 * [finished] is set by the outcome step to the episode it produced, so the runner can return it
 * without reading it back.
 */
class PipelineGraphContext(
    val spec: RunSpec,
    val runConfig: RunConfig,
    val onProgress: ProgressCallback
) {
    @Volatile
    var finished: Episode? = null

    val episode: Episode
        get() = spec.episode ?: throw IllegalStateException("A ${spec.purpose} run has no episode")

    val episodeId: Long
        get() = episode.id!!
}

/*
 * Values passed between nodes. They hold ids and small values only: the data itself is already in
 * the database, and every value is written into the run's checkpoint after its node completes.
 */

/** The run's input: the episode the run writes to. */
data class PipelineRunInput(val episodeId: Long)

/** Articles eligible after aggregate, cost gate and scoring of a window; empty when nothing is left. */
data class WindowSelection(val episodeId: Long, val articleIds: List<Long>)

/** Nothing is left to compose. A retry fails with [retryFailure]; any other run deletes its episode. */
data class NothingSelected(val episodeId: Long, val retryFailure: String)

/** What dedup selected, in its order; empty when nothing is left. Its links are saved on the episode. */
data class DedupOutcome(val episodeId: Long, val articleIds: List<Long>)

/** Where research and compose read their articles from. */
enum class ComposeSource {
    /** The links dedup just saved, with their follow-up annotations. */
    DEDUPED,

    /** The links of an earlier run, composed without follow-up annotations (a retry at compose). */
    LINKED,

    /** Articles scored against the run's focus, carried in [ArticlesToCompose.focusScores]. */
    FOCUS,

    /** The article set in the run's [com.aisummarypodcast.podcast.RunInput.ArticleSet]. */
    ARTICLE_SET
}

/**
 * A focus score of one article. Focus scores are never persisted (the stored score means relevance
 * to the podcast's topic), so the checkpoint carries them to compose.
 */
data class FocusScore(
    val articleId: Long,
    val relevanceScore: Int?,
    val summary: String?,
    val subtopic: String?,
    val newsType: String?,
    val developmentDate: String?
) {
    fun applyTo(article: Article): Article = article.copy(
        relevanceScore = relevanceScore,
        summary = summary,
        subtopic = subtopic,
        newsType = newsType,
        developmentDate = developmentDate
    )

    companion object {
        fun of(article: Article) = FocusScore(
            article.id!!, article.relevanceScore, article.summary, article.subtopic, article.newsType, article.developmentDate
        )
    }
}

/** What research and compose work on, in the order the selection produced. */
data class ArticlesToCompose(
    val episodeId: Long,
    val source: ComposeSource,
    val focusScores: List<FocusScore> = emptyList(),
    /** The dedup selection in dedup order, for [ComposeSource.DEDUPED]. */
    val articleIds: List<Long> = emptyList()
)

/** What research found; kept in the checkpoint, so a resumed compose does not research again. */
data class ResearchedArticles(val toCompose: ArticlesToCompose, val research: PreComposeResearch)

/**
 * The script is composed. A regular compose result is saved on the episode and only the topic order
 * travels on; a recomposed article set travels whole in [articleSetResult], since its outcome step is
 * what stores it.
 */
data class ComposedScript(
    val episodeId: Long,
    val source: ComposeSource,
    val topicOrder: List<String>,
    val articleSetResult: PipelineResult? = null
)

enum class PipelineRunStatus { COMPLETED, NOTHING_TO_COMPOSE }

data class PipelineRunOutput(val episodeId: Long, val status: PipelineRunStatus)

/** The articles and compose context research and compose of one run share. */
data class ComposeInput(val articles: List<FilteredArticle>, val context: ComposeContext)

/**
 * A retry found nothing to compose. Its checkpoint is never kept: resuming it would replay the empty
 * selection instead of selecting again.
 */
class NothingToComposeOnRetryException(message: String) : IllegalStateException(message)

/** The step a fresh run starts at, chosen from its spec. */
internal enum class FirstStep { FINALIZE_EXISTING, SELECT_WINDOW, SELECT_FOCUS, LOAD_LINKED, LOAD_ARTICLE_SET }

/** A preview's script, or null when nothing was eligible. */
data class PreviewOutput(val preview: PreviewResult?)
