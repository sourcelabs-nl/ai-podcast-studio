package com.aisummarypodcast.store

import com.aisummarypodcast.llm.DEDUP_GATE_STAGE
import com.aisummarypodcast.podcast.EpisodeService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest

/** The costs view names the gate model an episode actually ran on, read from its own requests. */
@SpringBootTest
class LlmCallGateModelTest {

    @Autowired lateinit var llmCallRepository: LlmCallRepository
    @Autowired lateinit var episodeService: EpisodeService

    @BeforeEach
    fun setUp() {
        llmCallRepository.deleteAll()
    }

    private fun call(stage: String, model: String, episodeId: Long) = llmCallRepository.save(
        LlmCall(
            startedAt = "2026-12-14T10:00:00Z",
            stage = stage,
            provider = "openrouter",
            model = model,
            durationMs = 100,
            inputTokens = 100,
            outputTokens = 0,
            cacheHit = false,
            outcome = "ok",
            episodeId = episodeId
        )
    )

    @Test
    fun `reports the model the episode's gate requests used`() {
        call("dedup", "deepseek/deepseek-v4.1-flash-1214", episodeId = 7L)
        call(DEDUP_GATE_STAGE, "liquid/d1.3-ultra", episodeId = 7L)
        call(DEDUP_GATE_STAGE, "typesafe/jev-1.13", episodeId = 8L)

        assertEquals("liquid/d1.3-ultra", episodeService.dedupGateModel(7L))
    }

    @Test
    fun `reports nothing for an episode whose gate never ran`() {
        call("dedup", "deepseek/deepseek-v4.1-flash-1214", episodeId = 9L)

        assertNull(episodeService.dedupGateModel(9L))
    }
}
