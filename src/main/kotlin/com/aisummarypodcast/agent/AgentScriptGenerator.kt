package com.aisummarypodcast.agent

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.llm.ChatClientFactory
import com.aisummarypodcast.llm.GeneratedScript
import com.aisummarypodcast.llm.LlmCallAttribution
import com.aisummarypodcast.llm.MAX_RETRIES
import com.aisummarypodcast.llm.RoleTagValidator
import com.aisummarypodcast.llm.TaggedComposeRequest
import com.aisummarypodcast.llm.TaggedScriptGenerator
import com.aisummarypodcast.llm.TokenUsage
import com.aisummarypodcast.llm.TopicOrderExtractor
import com.aisummarypodcast.llm.buildComposeOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import org.springframework.ai.agent.RunException
import org.springframework.ai.agent.graph.ModelGraphAgent
import org.springframework.ai.agent.graph.modelGraphAgent
import org.springframework.ai.chat.messages.UserMessage
import org.springframework.stereotype.Component
import kotlin.coroutines.cancellation.CancellationException

/**
 * Compose as a Spring AI Agent graph (graph sandbox only): write, validate the speaker tags, and on
 * a problem loop back to write with the correction, at most [MAX_RETRIES] times. The regular
 * compose does the same inside [com.aisummarypodcast.llm.RoleTagValidationAdvisor].
 *
 * The agent's conversation keeps every turn, so a correction follows the rejected script it refers
 * to, as the advisor arranges by hand. The first call sends the same prompt and options as the
 * regular compose, so the two share the LLM cache.
 */
@Component
class AgentScriptGenerator(
    private val chatClientFactory: ChatClientFactory,
    private val appProperties: AppProperties,
    private val topicOrderExtractor: TopicOrderExtractor
) : TaggedScriptGenerator {

    private val log = LoggerFactory.getLogger(javaClass)

    override suspend fun generate(request: TaggedComposeRequest): GeneratedScript {
        val (_, _, _, podcast, model, context, prompt) = request
        val chatModel = chatClientFactory.createChatModel(
            podcast.userId, model,
            useCache = !context.bypassLlmCache, attribution = LlmCallAttribution(episodeId = context.episodeId)
        )
        // The graph's own edges end the loop after MAX_RETRIES corrections.
        val accessor = RecordingModelAccessor(chatModel, buildComposeOptions(model, podcast, appProperties).build())
        val script = try {
            runInterruptible(Dispatchers.IO) { buildAgent(request, accessor).result(ComposeTurn(prompt, 0)).output() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RunException) {
            if (e.causedByInterrupt()) throw CancellationException("Compose agent interrupted").apply { initCause(e) }
            // The node's own failure (rejected script, provider error) is the episode's failure.
            throw e.cause ?: e
        }
        // reduce, not fold from TokenUsage(0, 0): a zero seed carries no reported cost, and plus
        // drops the reported cost when either part lacks one.
        val usage = accessor.responses.map(TokenUsage::fromChatResponse).reduce(TokenUsage::plus)
        return GeneratedScript(script, usage)
    }

    private fun buildAgent(request: TaggedComposeRequest, accessor: RecordingModelAccessor): ModelGraphAgent<ComposeTurn, String> {
        val validator = RoleTagValidator(request.roles, topicOrderExtractor)
        return modelGraphAgent(accessor) {
            val write = node<ComposeTurn, ScriptDraft>("write") { turn, ctx ->
                ScriptDraft(ctx.call(UserMessage(turn.message)).text.orEmpty(), turn.attempt)
            }
            val validate = node<ScriptDraft, CheckedDraft>("validate") { draft, _ ->
                val problem = validator.validate(draft.text)
                if (problem != null) log.warn("Compose agent {} (attempt {}/{})", problem.summary, draft.attempt + 1, MAX_RETRIES + 1)
                CheckedDraft(draft.text, draft.attempt, problem)
            }
            val reject = node<CheckedDraft, String>("reject") { checked, _ ->
                throw IllegalStateException(
                    "Compose LLM repeatedly ${checked.problem?.summary} after ${checked.attempt + 1} attempts. " +
                        "Allowed roles: ${request.roles.joinToString { "<$it>" }}"
                )
            }

            start then write then validate
            transformingEdge(validate, end, { it.problem == null }) { it.text }
            transformingEdge(validate, write, { it.attempt < MAX_RETRIES }) { ComposeTurn(it.problem!!.correction, it.attempt + 1) }
            edge(validate, reject)
            reject then end
        }
    }
}
