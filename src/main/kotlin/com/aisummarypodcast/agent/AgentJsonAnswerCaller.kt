package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.JsonAnswer
import com.aisummarypodcast.llm.JsonAnswerCaller
import com.aisummarypodcast.llm.JsonAnswerRequest
import io.github.resilience4j.retry.RetryRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.chatclient.ChatClientAgent
import org.springframework.stereotype.Component
import kotlin.coroutines.cancellation.CancellationException

/**
 * The JSON-answer call as a Spring AI Agent (graph sandbox only): a [ChatClientAgent] whose
 * [ParseRetryInterceptor] asks again with the correction while the answer does not parse. It takes
 * the attempt count of the regular call's Resilience4j instance, but has no backoff and does not
 * retry a provider error, which the regular call does.
 */
@Component
class AgentJsonAnswerCaller(private val retryRegistry: RetryRegistry) : JsonAnswerCaller {

    override suspend fun <T> call(request: JsonAnswerRequest<T>): JsonAnswer<T> {
        val maxAttempts = retryRegistry.retry(request.retryName).retryConfig.maxAttempts
        val interceptor = ParseRetryInterceptor(request, maxAttempts)
        val chatClient = request.chatClient.mutate().defaultOptions(request.options).build()
        val agent = ChatClientAgent.builder(chatClient).interceptor(interceptor).build()
        try {
            runInterruptible(Dispatchers.IO) { agent.result(request.promptForAttempt(1)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RunException) {
            if (e.causedByInterrupt()) throw CancellationException("Agent call interrupted").apply { initCause(e) }
            throw e.cause ?: e
        }
        return checkNotNull(interceptor.accepted) { "Agent for '${request.retryName}' finished without a parsed answer" }
    }
}
