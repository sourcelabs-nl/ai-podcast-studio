package com.aisummarypodcast.agent

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.config.BriefingProperties
import com.aisummarypodcast.config.EncryptionProperties
import com.aisummarypodcast.config.EpisodesProperties
import com.aisummarypodcast.config.FeedProperties
import com.aisummarypodcast.config.LlmProperties
import com.aisummarypodcast.llm.ChatClientFactory
import com.aisummarypodcast.llm.ComposeContext
import com.aisummarypodcast.llm.LlmCallAttribution
import com.aisummarypodcast.llm.PipelineStage
import com.aisummarypodcast.llm.ResolvedModel
import com.aisummarypodcast.llm.TaggedComposeRequest
import com.aisummarypodcast.llm.TokenUsage
import com.aisummarypodcast.llm.TopicOrderExtractor
import com.aisummarypodcast.store.Podcast
import com.aisummarypodcast.store.PodcastStyle
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.metadata.ChatResponseMetadata
import org.springframework.ai.chat.metadata.DefaultUsage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.openai.OpenAiChatOptions
import tools.jackson.databind.json.JsonMapper

class AgentScriptGeneratorTest {

    private val appProperties = AppProperties(
        llm = LlmProperties(),
        briefing = BriefingProperties(targetWords = 1000),
        episodes = EpisodesProperties(),
        feed = FeedProperties(),
        encryption = EncryptionProperties(masterKey = "test-key")
    )
    private val model = ResolvedModel(provider = "openrouter", model = "test/compose", cost = null, stage = PipelineStage.COMPOSE)
    private val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "AI", style = PodcastStyle.INTERVIEW)
    private val request = TaggedComposeRequest(
        kind = "interview", roles = setOf("interviewer", "expert"), articles = emptyList(), podcast = podcast,
        model = model, context = ComposeContext(episodeId = 7), prompt = "Write the interview."
    )
    private val chatModel = mockk<ChatModel>()
    private val chatClientFactory = mockk<ChatClientFactory> {
        every { createChatModel("u1", model, true, LlmCallAttribution(episodeId = 7)) } returns chatModel
    }
    private val generator = AgentScriptGenerator(chatClientFactory, appProperties, TopicOrderExtractor(JsonMapper.builder().build()))

    private val valid = "<interviewer>What happened?</interviewer><expert>o5 shipped.</expert>"
    private val untagged = "What happened? o5 shipped."

    private fun response(text: String, reportedCostUsd: Double? = null) = ChatResponse(
        listOf(Generation(AssistantMessage(text))),
        ChatResponseMetadata.builder().usage(DefaultUsage(100, 50))
            .apply { if (reportedCostUsd != null) keyValue(TokenUsage.REPORTED_COST_METADATA_KEY, reportedCostUsd) }
            .build()
    )

    @Test
    fun `the provider-reported cost of every attempt is summed into the script's usage`() = runTest {
        every { chatModel.call(any<Prompt>()) } returnsMany listOf(response(untagged, 0.004), response(valid, 0.007))

        val generated = generator.generate(request)

        assertEquals(0.011, generated.usage.reportedCostUsd!!, 1e-9)
    }

    @Test
    fun `a valid first script is returned after one call with the compose prompt and model`() = runTest {
        val prompts = mutableListOf<Prompt>()
        every { chatModel.call(capture(prompts)) } returns response(valid)

        val generated = generator.generate(request)

        assertEquals(valid, generated.rawScript)
        assertEquals(1, prompts.size)
        assertEquals(listOf("Write the interview."), prompts.single().instructions.map { it.text })
        assertEquals("test/compose", (prompts.single().options as OpenAiChatOptions).model)
    }

    @Test
    fun `an untagged script loops back with the correction after the rejected script`() = runTest {
        val prompts = mutableListOf<Prompt>()
        every { chatModel.call(capture(prompts)) } returnsMany listOf(response(untagged), response(valid))

        val generated = generator.generate(request)

        assertEquals(valid, generated.rawScript)
        val retry = prompts[1].instructions
        assertEquals(3, retry.size)
        assertEquals(untagged, (retry[1] as AssistantMessage).text)
        assertTrue((retry[2] as UserMessage).text!!.contains("no speaker tags"))
        // Both calls were paid for.
        assertEquals(200, generated.usage.inputTokens)
        assertEquals(100, generated.usage.outputTokens)
    }

    @Test
    fun `a script that stays untagged fails after three attempts`() = runTest {
        every { chatModel.call(any<Prompt>()) } returns response(untagged)

        val error = runCatching { generator.generate(request) }.exceptionOrNull() as IllegalStateException

        assertTrue(error.message!!.startsWith("Compose LLM repeatedly produced a script with no speaker tags after 3 attempts"))
        verify(exactly = 3) { chatModel.call(any<Prompt>()) }
    }

    @Test
    fun `a provider failure surfaces as itself, not wrapped by the agent`() = runTest {
        every { chatModel.call(any<Prompt>()) } throws IllegalStateException("provider down")

        val error = runCatching { generator.generate(request) }.exceptionOrNull() as IllegalStateException

        assertEquals("provider down", error.message)
    }

    @Test
    fun `an evaluation run that bypasses the LLM cache composes on an uncached model`() = runTest {
        val uncached = mockk<ChatModel> { every { call(any<Prompt>()) } returns response(valid) }
        every { chatClientFactory.createChatModel("u1", model, false, any()) } returns uncached
        val bypassing = request.copy(context = ComposeContext(episodeId = 7, runConfig = mockk { every { bypassLlmCache } returns true }))

        generator.generate(bypassing)

        verify(exactly = 1) { uncached.call(any<Prompt>()) }
        verify(exactly = 0) { chatModel.call(any<Prompt>()) }
    }
}
