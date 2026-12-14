package com.aisummarypodcast.llm

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.config.BriefingProperties
import com.aisummarypodcast.config.ComposeProperties
import com.aisummarypodcast.config.DedupGateProperties
import com.aisummarypodcast.config.DedupProperties
import com.aisummarypodcast.config.EncryptionProperties
import com.aisummarypodcast.config.EpisodesProperties
import com.aisummarypodcast.config.FeedProperties
import com.aisummarypodcast.config.LlmProperties
import com.aisummarypodcast.store.Article
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private val COVERED = listOf("Opus 5 release", "Mistral Series C")

class CoveredTopicGateTest {

    private val jevClient = mockk<JevClient>()

    private fun gate(properties: DedupGateProperties = DedupGateProperties()) = CoveredTopicGate(
        jevClient,
        AppProperties(
            llm = LlmProperties(dedup = DedupProperties(gate = properties)),
            briefing = BriefingProperties(),
            episodes = EpisodesProperties(),
            feed = FeedProperties(),
            encryption = EncryptionProperties(masterKey = "test"),
            compose = ComposeProperties(maxArticles = 40)
        )
    )

    private fun article(id: Long, title: String = "Article $id", summary: String? = "Summary $id") = Article(
        id = id,
        sourceId = "src-1",
        title = title,
        body = "Body of $id",
        url = "https://example.com/$id",
        contentHash = "hash-$id",
        summary = summary
    )

    private fun answering(vararg values: Pair<String, Double>, cost: Double? = 0.0007, requests: Int = 1) {
        every { jevClient.ask(any(), any(), any(), any(), any()) } returns
            JevAnswers(values.toMap(), inputTokens = 100, reportedCostUsd = cost, requests = requests)
    }

    @Test
    fun `asks the podcast's gate model and falls back to the configured one`() {
        val endpoints = mutableListOf<JevEndpoint>()
        every { jevClient.ask(any(), any(), any(), capture(endpoints), any()) } returns JevAnswers()

        gate(DedupGateProperties(model = "liquid/d1.3-ultra")).evaluate(listOf(article(1)), COVERED, "u1", model = "baseten/mammoth-1")
        gate(DedupGateProperties(model = "liquid/d1.3-ultra")).evaluate(listOf(article(1)), COVERED, "u1")

        assertEquals(listOf("baseten/mammoth-1", "liquid/d1.3-ultra"), endpoints.map { it.model })
    }

    @Test
    fun `excludes a candidate at or above the threshold and keeps one below it`() {
        answering("a1" to 0.95, "a2" to 0.8, "a3" to 0.2)

        val result = gate().evaluate(listOf(article(1), article(2), article(3)), COVERED, "u1")

        assertEquals(setOf(1L, 2L), result.excludedIds)
        assertTrue(result.answered)
        assertEquals(0.0007, result.reportedCostUsd)
    }

    @Test
    fun `an unanswered candidate is treated as not covered`() {
        answering("a1" to 0.99)

        val result = gate().evaluate(listOf(article(1), article(2)), COVERED, "u1")

        assertEquals(setOf(1L), result.excludedIds)
        assertTrue(result.answered)
    }

    @Test
    fun `an empty answer set leaves every candidate and reports no cost`() {
        every { jevClient.ask(any(), any(), any(), any(), any()) } returns JevAnswers.NONE

        val result = gate().evaluate(listOf(article(1), article(2)), COVERED, "u1")

        assertTrue(result.excludedIds.isEmpty())
        assertFalse(result.answered)
        assertNull(result.reportedCostUsd)
    }

    @Test
    fun `the gate reports its own tokens and requests`() {
        answering("a1" to 0.95, requests = 1)

        val result = gate().evaluate(listOf(article(1)), COVERED, "u1")

        assertEquals(100, result.inputTokens)
        assertEquals(1, result.requests)
    }

    @Test
    fun `a retried attempt is counted as the request it was`() {
        answering("a1" to 0.95, requests = 2)

        val result = gate().evaluate(listOf(article(1)), COVERED, "u1")

        assertEquals(2, result.requests)
    }

    @Test
    fun `a gate that answers nothing still reports what its attempts cost`() {
        // Those attempts reached the provider and were charged. Dropping them here would report the
        // gate as cheaper the worse it ran.
        every { jevClient.ask(any(), any(), any(), any(), any()) } returns
            JevAnswers(emptyMap(), inputTokens = 900, reportedCostUsd = 0.0007, requests = 3)

        val result = gate().evaluate(listOf(article(1)), COVERED, "u1")

        assertFalse(result.answered)
        assertEquals(3, result.requests)
        assertEquals(900, result.inputTokens)
        assertEquals(0.0007, result.reportedCostUsd)
    }

    @Test
    fun `no covered topics means no request`() {
        val result = gate().evaluate(listOf(article(1)), emptyList(), "u1")

        assertFalse(result.answered)
        verify(exactly = 0) { jevClient.ask(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a disabled gate makes no request`() {
        val result = gate(DedupGateProperties(enabled = false)).evaluate(listOf(article(1)), COVERED, "u1")

        assertFalse(result.answered)
        verify(exactly = 0) { jevClient.ask(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a covered candidate reporting a new development passes as a follow-up`() {
        // Episode 355's shape: a straight repeat stays out, new numbers about a covered model pass.
        answering("a1" to 0.96, "n1" to 0.23, "a2" to 0.94, "n2" to 0.73, "a3" to 0.9, "n3" to 0.5)

        val result = gate().evaluate(listOf(article(1), article(2), article(3)), COVERED, "u1")

        assertEquals(setOf(1L), result.excludedIds)
    }

    @Test
    fun `the follow-up threshold is configurable`() {
        answering("a1" to 0.96, "n1" to 0.6)

        val result = gate(DedupGateProperties(newDevelopmentThreshold = 0.7))
            .evaluate(listOf(article(1)), COVERED, "u1")

        assertEquals(setOf(1L), result.excludedIds)
    }

    @Test
    fun `each candidate is asked both whether it is covered and whether it is new`() {
        val questions = slot<Map<String, JevNoulQuestion>>()
        every { jevClient.ask(any(), any(), capture(questions), any(), any()) } returns JevAnswers(mapOf("a1" to 0.1))

        gate().evaluate(listOf(article(1)), COVERED, "u1")

        assertEquals(setOf("a1", "n1"), questions.captured.keys)
        assertTrue(questions.captured.getValue("a1").instructions.contains("`candidates.1` is about a topic that already appears"))
        assertTrue(questions.captured.getValue("n1").instructions.contains("`candidates.1` reports a development that no topic"))
    }

    @Test
    fun `the state carries the covered topics and truncated candidate summaries`() {
        val state = slot<Any>()
        every { jevClient.ask(any(), capture(state), any(), any(), any()) } returns JevAnswers(mapOf("a1" to 0.1))

        gate(DedupGateProperties(summaryMaxChars = 10))
            .evaluate(listOf(article(1, summary = "A very long summary indeed")), COVERED, "u1")

        @Suppress("UNCHECKED_CAST")
        val captured = state.captured as Map<String, Any>
        assertEquals(COVERED, captured["covered_topics"])

        @Suppress("UNCHECKED_CAST")
        val candidates = captured["candidates"] as Map<String, Map<String, String>>
        assertEquals("A very lon", candidates.getValue("1").getValue("summary"))
        assertEquals("Article 1", candidates.getValue("1").getValue("title"))
    }

    @Test
    fun `a candidate with no summary falls back to its body`() {
        val state = slot<Any>()
        every { jevClient.ask(any(), capture(state), any(), any(), any()) } returns JevAnswers(mapOf("a1" to 0.1))

        gate().evaluate(listOf(article(1, summary = null)), COVERED, "u1")

        @Suppress("UNCHECKED_CAST")
        val candidates = (state.captured as Map<String, Any>)["candidates"] as Map<String, Map<String, String>>
        assertEquals("Body of 1", candidates.getValue("1").getValue("summary"))
    }

    @Test
    fun `candidates are split into chunks that fit the character budget`() {
        // Each candidate is charged its title plus the summary cap plus a fixed overhead, so a
        // budget of three candidates' worth needs three requests for seven candidates.
        val perCandidate = "Article 1".length + 300 + 400
        val properties = DedupGateProperties(maxRequestChars = perCandidate * 3 + COVERED.sumOf { it.length + 4 })

        val chunks = gate(properties).chunkCandidates((1L..7L).map { article(it) }, COVERED)

        assertEquals(7, chunks.sumOf { it.size })
        assertTrue(chunks.all { it.size <= 3 })
    }

    @Test
    fun `chunks are evenly sized rather than leaving a tiny tail`() {
        // A real run of 186 candidates against 190 covered topics split 184 and 2 under a greedy
        // fill, and the second request carried the whole topic list to ask about two articles.
        val perCandidate = "Article 1".length + 300 + 400
        val properties = DedupGateProperties(maxRequestChars = perCandidate * 100 + COVERED.sumOf { it.length + 4 })

        val chunks = gate(properties).chunkCandidates((1L..186L).map { article(it) }, COVERED)

        assertEquals(186, chunks.sumOf { it.size })
        assertTrue(chunks.all { it.size <= 100 }, "every chunk fits the budget")
        assertTrue(chunks.minOf { it.size } >= chunks.maxOf { it.size } - 1, "chunks are within one of each other")
    }

    @Test
    fun `a single chunk is used when everything fits`() {
        val chunks = gate().chunkCandidates((1L..50L).map { article(it) }, COVERED)

        assertEquals(1, chunks.size)
    }

    @Test
    fun `answers and costs from several chunks are merged`() {
        val properties = DedupGateProperties(maxRequestChars = ("Article 1".length + 300 + 400) + COVERED.sumOf { it.length + 4 })
        every { jevClient.ask(any(), any(), any(), any(), any()) } returnsMany listOf(
            JevAnswers(mapOf("a1" to 0.95), reportedCostUsd = 0.0002),
            JevAnswers(mapOf("a2" to 0.10), reportedCostUsd = 0.0003)
        )

        val result = gate(properties).evaluate(listOf(article(1), article(2)), COVERED, "u1")

        assertEquals(setOf(1L), result.excludedIds)
        assertEquals(0.0005, result.reportedCostUsd!!, 1e-9)
        verify(exactly = 2) { jevClient.ask(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `one failing chunk leaves its candidates unexcluded without losing the other`() {
        val properties = DedupGateProperties(maxRequestChars = ("Article 1".length + 300 + 400) + COVERED.sumOf { it.length + 4 })
        every { jevClient.ask(any(), any(), any(), any(), any()) } returnsMany listOf(
            JevAnswers.NONE,
            JevAnswers(mapOf("a2" to 0.99), reportedCostUsd = 0.0003)
        )

        val result = gate(properties).evaluate(listOf(article(1), article(2)), COVERED, "u1")

        assertEquals(setOf(2L), result.excludedIds)
        assertTrue(result.answered)
    }

    @Test
    fun `covered topics larger than the whole budget ask nothing`() {
        val chunks = gate(DedupGateProperties(maxRequestChars = 5)).chunkCandidates(listOf(article(1)), COVERED)

        assertTrue(chunks.isEmpty())
    }

    @Test
    fun `the call names the episode the gate ran for`() {
        val caller = slot<JevCaller>()
        every { jevClient.ask(any(), any(), any(), any(), capture(caller)) } returns
            JevAnswers(mapOf("a1" to 0.1))

        gate().evaluate(listOf(article(1)), COVERED, "u1", episodeId = 214L)

        assertEquals(214L, caller.captured.episodeId)
        assertEquals(DEDUP_GATE_STAGE, caller.captured.stage)
    }

    @Test
    fun `a gate run outside an episode names none`() {
        val caller = slot<JevCaller>()
        every { jevClient.ask(any(), any(), any(), any(), capture(caller)) } returns
            JevAnswers(mapOf("a1" to 0.1))

        // The preview path deduplicates before any episode exists.
        gate().evaluate(listOf(article(1)), COVERED, "u1")

        assertNull(caller.captured.episodeId)
    }
}
