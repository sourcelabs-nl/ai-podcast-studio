package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.PastEpisodeMatch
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
        val select = node<Long, SelectedArticles>("select") { episodeId ->
            selectCalls++
            SelectedArticles(episodeId, listOf(11L, 12L))
        }
        val compose = node<SelectedArticles, String>("compose") { selected ->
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

    @Test
    fun `research kept in a checkpoint reads back whole, past episodes included`() {
        val run = RunIdentification.random()
        val research = PreComposeResearch(
            sources = listOf(BackgroundSource("query", "Title", "https://example.com", "snippet")),
            history = listOf(PastEpisodeMatch(346, "2026-12-04", "Topic A", "recap", isFocusEpisode = true)),
            researchCalls = 3
        )
        var failuresLeft = 1
        val agent = {
            graphAgent<Long, PreComposeResearch> {
                enable(CheckpointFeature(store))
                val researched = node<Long, ResearchedEpisode>("research") { ResearchedEpisode(it, research) }
                val compose = node<ResearchedEpisode, PreComposeResearch>("compose") {
                    if (failuresLeft-- > 0) throw IllegalStateException("crash") else it.research
                }
                start then researched then compose then end
            }
        }

        assertThrows<RunException> { agent().result(8L, run) }

        assertEquals(research, agent().result(8L, run).output())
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
            val select = node<Long, SelectedArticles>("select") { episodeId ->
                selectCalls++
                SelectedArticles(episodeId, listOf(11L))
            }
            val review = interrupt<SelectedArticles, ReviewDecision>("review") { ReviewRequest(it.episodeId) }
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
