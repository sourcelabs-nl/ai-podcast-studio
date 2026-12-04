package com.aisummarypodcast.agent

import org.springframework.ai.agent.ExecutionContext
import org.springframework.ai.agent.model.SimpleModelAccessor
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.chat.prompt.Prompt
import java.util.Collections

/**
 * Calls [chatModel] with [options] as the agent's default options, and keeps every response.
 *
 * The recording chat model from `ChatClientFactory.createChatModel` carries no options, so without
 * them the agent would send no model id. The kept responses let the caller add up the usage of each
 * call, rejected ones included. The number of calls is limited by the agent's
 * `GraphWalker.MAX_ITERATIONS`, not here.
 */
class RecordingModelAccessor(
    chatModel: ChatModel,
    private val options: ChatOptions
) : SimpleModelAccessor(chatModel) {

    private val received = Collections.synchronizedList(mutableListOf<ChatResponse>())

    val responses: List<ChatResponse> get() = synchronized(received) { received.toList() }

    override fun getDefaultOptions(): ChatOptions = options

    /** The overload the graph agents call in 0.8.0. */
    override fun call(prompt: Prompt, context: ExecutionContext): ChatResponse =
        super.call(prompt, context).also { received += it }
}
