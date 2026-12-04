package com.aisummarypodcast.llm

import io.github.resilience4j.kotlin.retry.executeSuspendFunction
import io.github.resilience4j.retry.RetryRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.stereotype.Component

/**
 * Runs one call whose answer must parse, asking again with a correction while it does not: Resilience4j owns the attempt count and backoff, and retries a
 * provider error as well as an answer that does not parse. The attempt number is tracked here
 * because each retry escalates the prompt with a correction, which the retry API does not expose.
 */
@Component
class RetryingJsonAnswerCaller(private val retryRegistry: RetryRegistry) {

    suspend fun <T> call(request: JsonAnswerRequest<T>): JsonAnswer<T> {
        var attempt = 0
        return retryRegistry.retry(request.retryName).executeSuspendFunction {
            attempt++
            val response = withContext(Dispatchers.IO) {
                request.chatClient.prompt()
                    .user(request.promptForAttempt(attempt))
                    .options(request.options)
                    .call()
                    .chatResponse()
            } ?: throw IllegalStateException("Empty response from LLM for ${request.retryName}")
            JsonAnswer(request.parse(response), response)
        }
    }
}
