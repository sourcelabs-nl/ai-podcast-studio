package com.aisummarypodcast.probe

import com.aisummarypodcast.llm.TokenUsage
import com.aisummarypodcast.user.ProviderConfig
import org.springframework.ai.chat.model.ChatModel
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.prompt.ChatOptions
import org.springframework.ai.chat.prompt.Prompt
import org.springframework.ai.openai.OpenAiChatModel
import java.io.File
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/** Thrown before a call that would start after the spend limit was reached. */
class ProbeBudgetExceeded(message: String) : RuntimeException(message)

/** Running OpenRouter-reported spend, per attack label and in total. */
class CostMeter(private val limitUsd: Double) {
    private val perLabel = linkedMapOf<String, Double>()
    private val calls = AtomicInteger()
    private val unreported = AtomicInteger()

    @Volatile
    var label: String = "setup"

    val totalUsd: Double @Synchronized get() = perLabel.values.sum()
    val callCount: Int get() = calls.get()
    val unreportedCalls: Int get() = unreported.get()

    @Synchronized
    fun costOf(name: String): Double = perLabel[name] ?: 0.0

    @Synchronized
    fun checkBudget() {
        if (perLabel.values.sum() >= limitUsd) throw ProbeBudgetExceeded("Spend ${"%.4f".format(perLabel.values.sum())} USD reached the limit of $limitUsd USD")
    }

    @Synchronized
    fun record(costUsd: Double?) {
        calls.incrementAndGet()
        if (costUsd == null) unreported.incrementAndGet()
        perLabel.merge(label, costUsd ?: 0.0, Double::plus)
    }
}

/** Delegates to [delegate], adding each call's provider-reported cost to [meter]. No cache involved. */
class MeteredChatModel(private val delegate: ChatModel, private val meter: CostMeter) : ChatModel {
    override fun call(prompt: Prompt): ChatResponse {
        meter.checkBudget()
        val response = delegate.call(prompt)
        meter.record(TokenUsage.fromChatResponse(response).reportedCostUsd)
        return response
    }

    override fun getDefaultOptions(): ChatOptions = delegate.defaultOptions

    override fun getOptions(): ChatOptions = delegate.options
}

object ProbeEnvironment {
    private val keyLine = Regex("""^\s*(?:export\s+)?OPENROUTER_API_KEY\s*=\s*["']?([^"'\s]+)["']?""")

    /** The key from the environment, else parsed from .envrc. Never printed. */
    fun openRouterKey(): String =
        System.getenv("OPENROUTER_API_KEY")?.takeIf { it.isNotBlank() }
            ?: File(".envrc").takeIf { it.exists() }?.readLines()?.firstNotNullOfOrNull { keyLine.find(it)?.groupValues?.get(1) }
            ?: error("OPENROUTER_API_KEY is neither set nor in .envrc")

    fun openRouterModel(timeout: Duration = Duration.ofMinutes(5)): OpenAiChatModel {
        val config = ProviderConfig("https://openrouter.ai/api", openRouterKey())
        return OpenAiChatModel.builder()
            .openAiClient(com.aisummarypodcast.llm.buildOpenAiClient(config, timeout))
            .openAiClientAsync(com.aisummarypodcast.llm.buildOpenAiClientAsync(config, timeout))
            .build()
    }
}
