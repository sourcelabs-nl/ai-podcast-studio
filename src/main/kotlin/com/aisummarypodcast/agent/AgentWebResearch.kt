package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.ChatClientFactory
import com.aisummarypodcast.llm.LlmCallAttribution
import com.aisummarypodcast.llm.ModelResolver
import com.aisummarypodcast.llm.PipelineStage
import com.aisummarypodcast.llm.RESEARCH_AGENT_STAGE
import com.aisummarypodcast.llm.UntrustedContent
import com.aisummarypodcast.llm.withRoutingAndReasoning
import com.aisummarypodcast.research.ResearchRequest
import com.aisummarypodcast.research.ResearchService
import com.aisummarypodcast.research.WebResearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import org.springframework.ai.agent.graph.GraphWalker
import org.springframework.ai.agent.graph.ModelGraphAgent
import org.springframework.ai.agent.graph.builtins.ToolCallLoop
import org.springframework.ai.openai.OpenAiChatOptions
import org.springframework.stereotype.Component
import kotlin.coroutines.cancellation.CancellationException

/**
 * Web research as a Spring AI Agent tool loop: the filter model searches, reads the results and
 * decides on its next query until it has enough or the budget is spent. A failed search
 * contributes nothing; the loop never throws for one, but does throw `CancellationException` when
 * its caller is cancelled.
 *
 * The model is built without the LLM cache: a replayed tool loop returns only its final answer and
 * issues no searches, so the run would find no sources. A failed run keeps what was found so far.
 */
@Component
class AgentWebResearch(
    private val chatClientFactory: ChatClientFactory,
    private val modelResolver: ModelResolver,
    private val researchService: ResearchService
) {

    private val log = LoggerFactory.getLogger(javaClass)

    /** Runs interruptibly, so a cancelled episode run stops the loop at its next blocking call. */
    suspend fun gather(request: ResearchRequest): WebResearchResult {
        val job = currentCoroutineContext()[Job]
        val tool = WebSearchTool(researchService, request.podcast.userId, request.queryCap) { job?.isActive == false }
        try {
            runInterruptible(Dispatchers.IO) { buildAgent(request, tool).result(buildPrompt(request)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isCancellationOfCaller()) throw CancellationException("Research agent interrupted").apply { initCause(e) }
            log.warn("[Research] Research agent failed for podcast '{}', keeping {} sources: {}",
                request.podcast.id, tool.sources.size, e.message)
        }
        return WebResearchResult(tool.sources, tool.searchCalls)
    }

    private fun buildAgent(request: ResearchRequest, tool: WebSearchTool): ModelGraphAgent<String, String> {
        val model = modelResolver.resolve(request.runConfig, PipelineStage.FILTER).copy(telemetryStage = RESEARCH_AGENT_STAGE)
        val chatModel = chatClientFactory.createChatModel(
            request.podcast.userId, model, useCache = false, attribution = LlmCallAttribution(episodeId = request.episodeId)
        )
        val options = OpenAiChatOptions.builder().model(model.model).temperature(0.3).withRoutingAndReasoning(model).build()
        // One model call per search plus the final answer, and one more for a model that overruns.
        val maxCalls = request.queryCap + 2
        return ModelGraphAgent.builder(ToolCallLoop.create(), RecordingModelAccessor(chatModel, options))
            .tools(tool)
            .attribute(GraphWalker.MAX_ITERATIONS) { toolLoopNodes(maxCalls) }
            .instructions(INSTRUCTIONS.format(request.queryCap))
            .build()
    }

    /** ToolCallLoop runs one node for the first model call and two (execute tool, send result) per further call. */
    private fun toolLoopNodes(modelCalls: Int) = 2 * modelCalls - 1

    internal fun buildPrompt(request: ResearchRequest): String =
        "Podcast topic: ${request.podcast.topic}\nSubjects of today's episode:\n" +
            UntrustedContent.delimit(request.subjects.joinToString("\n") { "- $it" })

    private companion object {
        const val INSTRUCTIONS =
            "You research background for a news podcast episode. Use the search tool to find recent, " +
                "factual context for the subjects you are given: what happened, who is involved, and why it " +
                "matters. Search the most newsworthy subjects first, one specific query per search, and refine " +
                "a query when its results are off target. You have at most %d searches. When you have enough, " +
                "or the budget is spent, answer with one line per subject saying what you found."
    }
}
