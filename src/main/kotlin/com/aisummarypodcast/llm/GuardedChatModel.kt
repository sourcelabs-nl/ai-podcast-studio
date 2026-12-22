package com.aisummarypodcast.llm

import org.springframework.ai.chat.messages.MessageType
import org.springframework.ai.chat.messages.SystemMessage
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.chat.prompt.Prompt
import reactor.core.publisher.Flux

/**
 * Puts [UntrustedContent.SYSTEM_MESSAGE] at the start of every request. [ChatClientFactory] wraps
 * every model in this, so no stage can call one without it. A caller's own system message follows it.
 */
class GuardedChatModel(private val delegate: ChatModel) : ChatModel {

    override fun call(prompt: Prompt): ChatResponse = delegate.call(guarded(prompt))

    override fun stream(prompt: Prompt): Flux<ChatResponse> = delegate.stream(guarded(prompt))

    override fun getDefaultOptions(): ChatOptions = delegate.defaultOptions

    // ChatClient bases its request options on this one, see CachingChatModel.getOptions.
    override fun getOptions(): ChatOptions = delegate.options

    private fun guarded(prompt: Prompt): Prompt {
        val (system, conversation) = prompt.instructions.partition { it.messageType == MessageType.SYSTEM }
        val text = (listOf(UntrustedContent.SYSTEM_MESSAGE) + system.mapNotNull { it.text }).joinToString("\n\n")
        return Prompt(listOf(SystemMessage(text)) + conversation, prompt.options)
    }
}
