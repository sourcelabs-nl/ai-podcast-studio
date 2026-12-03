package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.JsonAnswer
import com.aisummarypodcast.llm.JsonAnswerRequest
import org.slf4j.LoggerFactory
import org.springframework.ai.agent.ExecutionContext
import org.springframework.ai.agent.model.ModelCallInterceptor
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.prompt.Prompt

/**
 * Parses each model answer with [request]'s parser and, while it does not parse, calls again with
 * the corrected prompt, at most [maxAttempts] calls. The retry replaces the user message rather than
 * adding a turn, so attempt n sends the same text as the regular caller's attempt n and the two share
 * the LLM cache. Provider errors are not retried here. One instance per call: it keeps the answer.
 */
class ParseRetryInterceptor<T>(
    private val request: JsonAnswerRequest<T>,
    private val maxAttempts: Int
) : ModelCallInterceptor {

    private val log = LoggerFactory.getLogger(javaClass)

    @Volatile
    var accepted: JsonAnswer<T>? = null
        private set

    override fun aroundModelCall(jp: ModelCallInterceptor.Joinpoint, prompt: Prompt, context: ExecutionContext): ChatResponse {
        var attempt = 1
        var current = prompt
        while (true) {
            val response = jp.proceed(current, context)
            try {
                accepted = JsonAnswer(request.parse(response), response)
                return response
            } catch (e: Exception) {
                if (e.causedByInterrupt() || attempt >= maxAttempts) throw e
                log.warn("[Agent] Answer for '{}' did not parse (attempt {}/{}): {}", request.retryName, attempt, maxAttempts, e.message)
                attempt++
                current = withUserText(prompt, request.promptForAttempt(attempt))
            }
        }
    }

    private fun withUserText(prompt: Prompt, text: String): Prompt {
        val messages = prompt.instructions.toMutableList()
        val last = messages.indexOfLast { it is UserMessage }
        check(last >= 0) { "Prompt for '${request.retryName}' has no user message" }
        messages[last] = UserMessage(text)
        return Prompt(messages, prompt.options)
    }
}
