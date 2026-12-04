package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.EvaluationRunProvenance
import com.aisummarypodcast.llm.LlmCostSource
import com.aisummarypodcast.llm.PastEpisodeMatch
import com.aisummarypodcast.llm.PipelineResult
import com.aisummarypodcast.research.BackgroundSource
import com.aisummarypodcast.research.PreComposeResearch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.ai.agent.InteractionRequiredException
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.RunIdentification
import org.springframework.ai.agent.checkpoint.CheckpointFeature
import org.springframework.ai.agent.graph.GraphAgent
import org.springframework.ai.agent.graph.graphAgent
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient

@SpringBootTest
class SqliteCheckpointStoreTest {

    @Autowired lateinit var store: SqliteCheckpointStore
    @Autowired lateinit var jdbcClient: JdbcClient

    private var selectCalls = 0
    private var composeCalls = 0
    private var composeFailuresLeft = 0

    @BeforeEach
    fun setUp() {
        jdbcClient.sql("DELETE FROM agent_checkpoint").update()
        selectCalls = 0
        composeCalls = 0
        composeFailuresLeft = 0
    }

    private fun buildAgent(): GraphAgent<Long, String> = graphAgent {
        enable(CheckpointFeature(store))
        val select = node<Long, WindowSelection>("select") { episodeId ->
            selectCalls++
            WindowSelection(episodeId, listOf(11L, 12L))
        }
        val compose = node<WindowSelection, String>("compose") { selected ->
            composeCalls++
            if (composeFailuresLeft-- > 0) throw IllegalStateException("provider down")
            "episode ${selected.episodeId}: ${selected.articleIds.joinToString()}"
        }
        start then select then compose then end
    }

    @Test
    fun `a failed run keeps its checkpoint and resumes after the last completed node`() {
        val run = RunIdentification.random()
        composeFailuresLeft = 1

        assertThrows<RunException> { buildAgent().result(7L, run) }
        assertNotNull(store.getLatestSnapshot(run), "the failed run keeps a checkpoint")

        // A fresh agent stands in for an application restart.
        val output = buildAgent().result(7L, run).output()

        assertEquals("episode 7: 11, 12", output)
        assertEquals(1, selectCalls, "the completed node is not run again")
        assertEquals(2, composeCalls)
    }

    /**
     * Writes [value] as a node output into a SQLite checkpoint, fails the next node once, and
     * returns what the resumed node read back from the checkpoint.
     */
    private inline fun <reified T : Any> readBack(value: T): T {
        val run = RunIdentification.random()
        var failuresLeft = 1
        val agent = {
            graphAgent<Long, T> {
                enable(CheckpointFeature(store))
                val produce = node<Long, T>("produce") { value }
                val consume = node<T, T>("consume") {
                    if (failuresLeft-- > 0) throw IllegalStateException("crash") else it
                }
                start then produce then consume then end
            }
        }
        assertThrows<RunException> { agent().result(1L, run) }
        return agent().result(1L, run).output()
    }

    @Test
    fun `every pipeline node output reads back whole from a checkpoint`() {
        val focused = ArticlesToCompose(
            7L, ComposeSource.FOCUS, listOf(FocusScore(11L, 8, "summary", "models", "RELEASE", "2026-12-01"))
        )
        val research = PreComposeResearch(
            sources = listOf(BackgroundSource("query", "Title", "https://example.com", "snippet")),
            history = listOf(PastEpisodeMatch(346, "2026-12-04", "Topic A", "recap", isFocusEpisode = true)),
            researchCalls = 3
        )
        val articleSetResult = PipelineResult(
            script = "[HOST] Hello", filterModel = "f", composeModel = "c", llmCostCents = 3,
            llmCostSource = LlmCostSource.API, processedArticleIds = listOf(11L, 12L),
            articleTopics = mapOf(11L to "Topic A"), followUpAnnotations = mapOf(12L to "follow"),
            topicOrder = listOf("Topic A"), composeReportedCostCents = 1.25,
            provenance = EvaluationRunProvenance("hash", "variety", "c", 0.7, cacheBypassed = true, cacheHit = false, toolsFired = mapOf("webSearches" to 2))
        )
        // One call per type: a node's declared output type is what the checkpoint reads back into.
        PipelineRunInput(7L).let { assertEquals(it, readBack(it)) }
        WindowSelection(7L, listOf(12L, 11L)).let { assertEquals(it, readBack(it)) }
        NothingSelected(7L, "No eligible articles").let { assertEquals(it, readBack(it)) }
        DedupOutcome(7L, hasArticles = true).let { assertEquals(it, readBack(it)) }
        assertEquals(focused, readBack(focused))
        ResearchedArticles(focused, research).let { assertEquals(it, readBack(it)) }
        ComposedScript(7L, ComposeSource.DEDUPED, listOf("Topic A")).let { assertEquals(it, readBack(it)) }
        ComposedScript(7L, ComposeSource.ARTICLE_SET, listOf("Topic A"), articleSetResult).let { assertEquals(it, readBack(it)) }
        PipelineRunOutput(7L, PipelineRunStatus.COMPLETED).let { assertEquals(it, readBack(it)) }
    }

    @Test
    fun `a successful run removes its checkpoint`() {
        val run = RunIdentification.random()

        buildAgent().result(7L, run)

        assertNull(store.getLatestSnapshot(run))
        assertEquals(0, jdbcClient.sql("SELECT COUNT(*) FROM agent_checkpoint").query(Int::class.java).single())
    }

    @Test
    fun `a run paused for review survives in SQLite and resumes with the reviewer's answer`() {
        val run = RunIdentification.random()
        fun reviewAgent(): GraphAgent<Long, String> = graphAgent {
            enable(CheckpointFeature(store))
            val select = node<Long, WindowSelection>("select") { episodeId ->
                selectCalls++
                WindowSelection(episodeId, listOf(11L))
            }
            val review = interrupt<WindowSelection, ReviewDecision>("review") { ReviewRequest(it.episodeId) }
            val record = node<ReviewDecision, String>("record") { if (it.approved) "approved" else "discarded" }
            start then select then review then record then end
        }

        val pause = assertThrows<InteractionRequiredException> { reviewAgent().result(7L, run) }
        assertEquals(ReviewRequest(7L), pause.payload)
        assertNotNull(store.getLatestSnapshot(run), "the paused run keeps a checkpoint")

        val output = reviewAgent().resumeResult(run, ReviewDecision(approved = true)).output()

        assertEquals("approved", output)
        assertEquals(1, selectCalls, "nothing before the pause runs again")
        assertNull(store.getLatestSnapshot(run))
    }

    @Test
    fun `delete removes only the given run`() {
        val failed = RunIdentification.random()
        val other = RunIdentification.random()
        composeFailuresLeft = 2
        assertThrows<RunException> { buildAgent().result(1L, failed) }
        assertThrows<RunException> { buildAgent().result(2L, other) }

        store.delete(failed)

        assertNull(store.getLatestSnapshot(failed))
        assertNotNull(store.getLatestSnapshot(other))
    }
}
