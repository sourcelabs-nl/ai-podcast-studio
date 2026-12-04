package com.aisummarypodcast.research

import com.aisummarypodcast.agent.AgentWebResearch
import com.aisummarypodcast.llm.EpisodeHistoryRepository
import com.aisummarypodcast.llm.PastEpisodeMatch
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.store.Podcast
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PreComposeResearchServiceTest {

    private val deepDive = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "AI", deepDiveEnabled = true)
    private val regular = deepDive.copy(deepDiveEnabled = false)

    private val webResearch = mockk<AgentWebResearch>()
    private val historyRepository = mockk<EpisodeHistoryRepository> {
        every { search(any(), any(), any()) } returns emptyList()
    }
    private val recorder = mockk<ResearchSourceRecorder>(relaxed = true)
    private val service = PreComposeResearchService(webResearch, historyRepository, recorder)
    private val runConfig = RunConfig(
        models = emptyMap(), reasoningEffort = emptyMap(),
        providerPreferences = com.aisummarypodcast.llm.ProviderPreferences.DEFAULT,
        targetWords = 1500, researchQueryCap = null, bypassLlmCache = false
    )
    private val source = BackgroundSource("o5 launch", "o5", "https://example.com/o5", "snippet")

    @Test
    fun `the research agent searches for a deep-dive episode and its sources are recorded`() = runTest {
        coEvery { webResearch.gather(any()) } returns WebResearchResult(listOf(source), searchCalls = 2)

        val research = service.research(ResearchRequest(deepDive, listOf("o5", "EU AI Act"), runConfig, episodeId = 230))

        assertEquals(listOf(source), research.sources)
        assertEquals(2, research.researchCalls)
        verify { recorder.replace(230, listOf(source)) }
    }

    @Test
    fun `a regular podcast without deep dive runs no search but still gets history`() = runTest {
        val match = PastEpisodeMatch(5, "2026-09-20", "o5 preview", "The o5 preview.")
        every { historyRepository.search("p1", "o5", HISTORY_MATCHES_PER_SUBJECT) } returns listOf(match)

        val research = service.research(ResearchRequest(regular, listOf("o5"), runConfig, episodeId = 230))

        assertEquals(listOf(match), research.history)
        assertTrue(research.sources.isEmpty())
        assertEquals(0, research.researchCalls)
        coVerify(exactly = 0) { webResearch.gather(any()) }
        verify(exactly = 0) { recorder.replace(any(), any()) }
    }

    @Test
    fun `a focus episode researches even without deep dive`() = runTest {
        coEvery { webResearch.gather(any()) } returns WebResearchResult(listOf(source), searchCalls = 1)

        val research = service.research(ResearchRequest(regular, listOf("Claude Opus 5.5"), runConfig, focusEpisode = true, episodeId = 31))

        assertEquals(1, research.researchCalls)
        verify { recorder.replace(31, any()) }
    }

    @Test
    fun `history is looked up for at most five subjects and each episode is kept once`() = runTest {
        val subjects = (1..7).map { "s$it" }
        val shared = PastEpisodeMatch(5, "2026-09-20", "t", "r", isFocusEpisode = true)
        every { historyRepository.search("p1", any(), HISTORY_MATCHES_PER_SUBJECT) } returns listOf(shared)

        val research = service.research(ResearchRequest(regular, subjects, runConfig))

        assertEquals(listOf(shared), research.history)
        assertTrue(research.history.single().isFocusEpisode)
        verify(exactly = HISTORY_SUBJECT_CAP) { historyRepository.search("p1", any(), any()) }
    }

    @Test
    fun `a preview records no sources`() = runTest {
        coEvery { webResearch.gather(any()) } returns WebResearchResult(listOf(source), searchCalls = 1)

        val research = service.research(ResearchRequest(deepDive, listOf("o5"), runConfig, episodeId = null))

        assertEquals(1, research.sources.size)
        verify(exactly = 0) { recorder.replace(any(), any()) }
    }
}
