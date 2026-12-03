package com.aisummarypodcast.llm

import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.openai.OpenAiChatOptions

/**
 * Runs one call whose answer must parse, asking again with a correction while it does not. The
 * regular stages use [RetryingJsonAnswerCaller]; the graph sandbox plugs in an agent.
 */
interface JsonAnswerCaller {
    suspend fun <T> call(request: JsonAnswerRequest<T>): JsonAnswer<T>
}

/**
 * One JSON-answer call. [parse] throws on an unusable answer, which triggers the next attempt.
 * Every attempt sends [promptForAttempt]: from attempt 2 the prompt is followed by a blank line and
 * that attempt's [correction], so a retry is never the byte-identical prompt that [CachingChatModel]
 * would replay. [retryName] names the Resilience4j instance whose attempt count applies.
 */
data class JsonAnswerRequest<T>(
    val chatClient: ChatClient,
    val prompt: String,
    val options: OpenAiChatOptions.Builder,
    val retryName: String,
    val parse: (ChatResponse) -> T,
    val correction: (attempt: Int) -> String,
    /**
     * A converter's format instructions, appended after the prompt and any correction exactly as
     * `ChatClient.responseEntity(converter)` appends them, so the request text and its cache key
     * match a structured-output call.
     */
    val formatInstructions: String? = null
) {
    fun promptForAttempt(attempt: Int): String {
        val text = if (attempt <= 1) prompt else "$prompt\n\n${correction(attempt)}"
        return formatInstructions?.let { text + System.lineSeparator() + it } ?: text
    }
}

/** The parsed value of the accepted answer, and that answer's response for usage and cost. */
data class JsonAnswer<T>(val value: T, val response: ChatResponse)
