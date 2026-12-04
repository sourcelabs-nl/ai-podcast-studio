package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.ChatClientFactory
import com.aisummarypodcast.llm.LlmCallAttribution
import com.aisummarypodcast.llm.ModelResolver
import com.aisummarypodcast.llm.PipelineStage
import com.aisummarypodcast.llm.ProviderPreferences
import com.aisummarypodcast.llm.RESEARCH_AGENT_STAGE
import com.aisummarypodcast.llm.ResolvedModel
import com.aisummarypodcast.llm.RunConfig
import com.aisummarypodcast.research.ResearchRequest
import com.aisummarypodcast.research.ResearchService
import com.aisummarypodcast.research.TavilyResponse
import com.aisummarypodcast.research.TavilyResult
import com.aisummarypodcast.store.Podcast
import io.mockk.every
import org.junit.jupiter.api.assertThrows
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.openai.OpenAiChatOptions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AgentWebResearchTest {

    private val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "AI", deepDiveEnabled = true)
    private val runConfig = RunConfig(emptyMap(), emptyMap(), ProviderPreferences.DEFAULT, 1000, null, false)
    private val request = ResearchRequest(podcast, listOf("o5 launch"), runConfig, episodeId = 7)
    private val model = ResolvedModel("openrouter", "test/filter", null, PipelineStage.FILTER)
    private val modelResolver = mockk<ModelResolver> { every { resolve(runConfig, PipelineStage.FILTER) } returns model }
    private val researchService = mockk<ResearchService>()
    private val chatModel = mockk<ChatModel>()
    private val chatClientFactory = mockk<ChatClientFactory> {
        // Every model call of the loop goes through this one recording model, so each is attributed to the episode.
        every { createChatModel("u1", match { it.telemetryStage == RESEARCH_AGENT_STAGE }, false, LlmCallAttribution(episodeId = 7)) } returns chatModel
    }
    init {
        every { modelResolver.resolve(any(), PipelineStage.FILTER) } returns model
    }
    private val research = AgentWebResearch(chatClientFactory, modelResolver, researchService)

    private fun toolCall(query: String) = response(
        AssistantMessage.builder().content("")
            .toolCalls(listOf(AssistantMessage.ToolCall("call-$query", "function", "search", """{"query":"$query"}""")))
            .build()
    )

    private fun response(message: AssistantMessage) = ChatResponse(listOf(Generation(message)))

    @Test
    fun `the agent searches in a tool loop and every source it was shown goes to compose`() {
        val prompts = mutableListOf<Prompt>()
        every { chatModel.call(capture(prompts)) } returnsMany listOf(
            toolCall("o5 launch"),
            response(AssistantMessage("o5 launch: released on Tuesday."))
        )
        every { researchService.search("u1", "o5 launch", any()) } returns
            TavilyResponse(listOf(TavilyResult("o5 is out", "https://example.com/o5", "OpenAI released o5.")))

        val result = runBlocking { research.gather(request) }

        assertEquals(listOf("https://example.com/o5"), result.sources.map { it.url })
        assertEquals(1, result.searchCalls)
        // The recording model carries no options, so the agent's default options must name the model.
        assertEquals("test/filter", (prompts.first().options as OpenAiChatOptions).model)
    }

    @Test
    fun `a failing model keeps the sources found before it failed`() {
        every { chatModel.call(any<Prompt>()) } returns toolCall("o5 launch") andThenThrows IllegalStateException("provider down")
        every { researchService.search("u1", "o5 launch", any()) } returns
            TavilyResponse(listOf(TavilyResult("o5 is out", "https://example.com/o5", "OpenAI released o5.")))

        val result = runBlocking { research.gather(request) }

        assertEquals(1, result.sources.size)
    }

    @Test
    fun `a model that keeps searching past the budget is stopped by the agent's iteration limit`() {
        val queryCap = 2
        every { chatModel.call(any<Prompt>()) } returns toolCall("again")
        every { researchService.search(any(), any(), any()) } returns TavilyResponse()

        runBlocking { research.gather(request.copy(runConfig = runConfig.copy(researchQueryCap = queryCap))) }

        verify(exactly = queryCap + 2) { chatModel.call(any<Prompt>()) }
        verify(exactly = queryCap) { researchService.search(any(), any(), any()) }
    }

    @Test
    fun `cancelling the caller interrupts a search in flight and ends the loop`() = runBlocking {
        val searching = CountDownLatch(1)
        every { chatModel.call(any<Prompt>()) } returns toolCall("slow")
        every { researchService.search(any(), any(), any()) } answers {
            searching.countDown()
            Thread.sleep(10_000)
            TavilyResponse()
        }

        val job = launch(Dispatchers.IO) { research.gather(request) }
        searching.await(5, TimeUnit.SECONDS)
        withTimeout(2_000) { job.cancelAndJoin() }

        assertTrue(job.isCancelled)
        verify(exactly = 1) { researchService.search(any(), any(), any()) }
    }

    @Test
    fun `the search tool stops searching once the budget is spent`() {
        every { researchService.search(any(), any(), any()) } returns TavilyResponse()
        val tool = WebSearchTool(researchService, "u1", queryCap = 1)

        tool.search("first")
        val answer = tool.search("second")

        assertEquals("Search budget used up. Do not search again; answer now.", answer)
        assertEquals(1, tool.searchCalls)
        verify(exactly = 1) { researchService.search(any(), any(), any()) }
    }

    @Test
    fun `a failed search tells the model instead of failing the loop`() {
        every { researchService.search(any(), any(), any()) } throws IllegalStateException("tavily down")

        val answer = WebSearchTool(researchService, "u1", queryCap = 3).search("o5")

        assertEquals("The search failed. Try another query or answer with what you have.", answer)
    }

    @Test
    fun `a search after the caller was cancelled searches nothing and re-arms the interrupt`() {
        // An HTTP client can clear the thread's interrupt flag, so the tool checks the caller itself.
        val tool = WebSearchTool(researchService, "u1", queryCap = 3) { true }

        try {
            assertThrows<kotlinx.coroutines.CancellationException> { tool.search("o5") }
            assertTrue(Thread.currentThread().isInterrupted, "the next blocking call of the loop is interrupted")
        } finally {
            Thread.interrupted()
        }
        verify(exactly = 0) { researchService.search(any(), any(), any()) }
    }
}
