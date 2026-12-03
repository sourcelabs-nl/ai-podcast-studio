package com.aisummarypodcast.agent

import org.springframework.ai.agent.ExecutionContext
import org.springframework.ai.agent.model.SimpleModelAccessor
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.chat.prompt.Prompt
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Calls [chatModel] with [options] as the agent's default options, at most [maxCalls] times.
 *
 * The recording chat model from `ChatClientFactory.createChatModel` carries no options, so without
 * them the agent would send no model id. The cap exists because `ToolCallLoop` has no iteration
 * limit of its own (spring-ai-agent 0.8.0 source): a model that ignores the tool's "budget used up" answer would loop on. Past the
 * cap the call throws, which ends the run.
 *
 * It keeps every response, so the caller can add up the usage of each call, rejected ones included.
 */
class BudgetedModelAccessor(
    chatModel: ChatModel,
    private val options: ChatOptions,
    private val maxCalls: Int,
    /** Names the agent in the cap's error, such as "Research agent". */
    private val agentName: String
) : SimpleModelAccessor(chatModel) {

    private val calls = AtomicInteger()
    private val received = Collections.synchronizedList(mutableListOf<ChatResponse>())

    val responses: List<ChatResponse> get() = synchronized(received) { received.toList() }

    override fun getDefaultOptions(): ChatOptions = options

    /** The overload `ToolCallLoop` calls in 0.8.0; streaming runs are not capped. */
    override fun call(prompt: Prompt, context: ExecutionContext): ChatResponse {
        check(calls.incrementAndGet() <= maxCalls) { "$agentName exceeded its $maxCalls model calls" }
        return super.call(prompt, context).also { received += it }
    }
}
