package com.aisummarypodcast.llm

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.messages.MessageType
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.chat.prompt.Prompt

class GuardedChatModelTest {

    private val sent = slot<Prompt>()
    private val delegate = mockk<ChatModel> { every { call(capture(sent)) } returns ChatResponse(emptyList()) }
    private val model = GuardedChatModel(delegate)

    @Test
    fun `a request without a system message gets the rule on outside content first`() {
        val options = ChatOptions.builder().model("m").build()
        model.call(Prompt(listOf(UserMessage("task")), options))

        assertEquals(listOf(MessageType.SYSTEM, MessageType.USER), sent.captured.instructions.map { it.messageType })
        assertEquals(UntrustedContent.SYSTEM_MESSAGE, sent.captured.instructions.first().text)
        assertSame(options, sent.captured.options)
    }

    @Test
    fun `a caller's own system message follows the rule, and the conversation keeps its order`() {
        model.call(Prompt(listOf(SystemMessage("research"), UserMessage("a"), AssistantMessage("b"), UserMessage("c"))))

        assertEquals("${UntrustedContent.SYSTEM_MESSAGE}\n\nresearch", sent.captured.instructions.first().text)
        assertEquals(listOf("a", "b", "c"), sent.captured.instructions.drop(1).map { it.text })
    }
}
