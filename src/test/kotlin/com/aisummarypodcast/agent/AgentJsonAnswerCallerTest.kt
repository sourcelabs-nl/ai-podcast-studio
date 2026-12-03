package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.JsonAnswerCaller
import com.aisummarypodcast.llm.JsonAnswerRequest
import com.aisummarypodcast.llm.RetryingJsonAnswerCaller
import com.aisummarypodcast.testRetryRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.openai.OpenAiChatOptions

class AgentJsonAnswerCallerTest {

    private val retryRegistry = testRetryRegistry(maxAttempts = 3)
    private val agentCaller = AgentJsonAnswerCaller(retryRegistry)

    private fun response(text: String) = ChatResponse(listOf(Generation(AssistantMessage(text))))

    private fun request(chatModel: ChatModel, formatInstructions: String? = null) = JsonAnswerRequest(
        chatClient = ChatClient.builder(chatModel).build(),
        prompt = "Score this",
        options = OpenAiChatOptions.builder().model("test/filter").temperature(0.3),
        retryName = "article-scoring",
        parse = { r -> r.result!!.output.text!!.toInt() },
        correction = { attempt -> "Retry $attempt: answer with a number." },
        formatInstructions = formatInstructions
    )

    private fun scripted(vararg answers: String): Pair<ChatModel, MutableList<Prompt>> {
        val prompts = mutableListOf<Prompt>()
        val model = mockk<ChatModel> {
            every { call(capture(prompts)) } returnsMany answers.map(::response)
            every { defaultOptions } returns OpenAiChatOptions.builder().build()
            every { options } returns OpenAiChatOptions.builder().build()
        }
        return model to prompts
    }

    private fun userTexts(prompts: List<Prompt>) = prompts.map { p -> p.userMessage.text }

    @Test
    fun `an answer that does not parse is asked again with the correction and the next answer is parsed`() = runTest {
        val (model, prompts) = scripted("forty-two", "42")

        val answer = agentCaller.call(request(model))

        assertEquals(42, answer.value)
        assertEquals(listOf("Score this", "Score this\n\nRetry 2: answer with a number."), userTexts(prompts))
        assertEquals("test/filter", (prompts.first().options as OpenAiChatOptions).model)
    }

    @Test
    fun `the agent sends the same prompts as the regular caller, so the two share the LLM cache`() = runTest {
        suspend fun promptsOf(caller: JsonAnswerCaller): List<String?> {
            val (model, prompts) = scripted("x", "y", "7")
            caller.call(request(model, formatInstructions = "Answer as a JSON number."))
            return userTexts(prompts)
        }

        val agentPrompts = promptsOf(agentCaller)
        assertEquals(promptsOf(RetryingJsonAnswerCaller(retryRegistry)), agentPrompts)
        // Every attempt, the first included, ends with the format instructions.
        assertEquals(3, agentPrompts.count { it!!.endsWith(System.lineSeparator() + "Answer as a JSON number.") })
    }

    @Test
    fun `an answer that never parses fails with the parser's error after the configured attempts`() = runTest {
        val (model, _) = scripted("a", "b", "c")

        val error = runCatching { agentCaller.call(request(model)) }.exceptionOrNull()

        assertEquals(NumberFormatException::class, error!!::class)
        verify(exactly = 3) { model.call(any<Prompt>()) }
    }

    @Test
    fun `a provider error surfaces as itself and is not retried by the agent`() = runTest {
        val model = mockk<ChatModel> {
            every { call(any<Prompt>()) } throws IllegalStateException("provider down")
            every { defaultOptions } returns OpenAiChatOptions.builder().build()
            every { options } returns OpenAiChatOptions.builder().build()
        }

        val error = runCatching { agentCaller.call(request(model)) }.exceptionOrNull()

        assertEquals("provider down", error!!.message)
        verify(exactly = 1) { model.call(any<Prompt>()) }
    }
}
