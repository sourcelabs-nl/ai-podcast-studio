package com.aisummarypodcast.llm

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.agent.AgentScriptGenerator
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import kotlin.time.measureTimedValue

/**
 * The compose call shared by the speaker-tagged script styles (dialogue and interview): the compose
 * agent writes the script and validates its speaker tags, and the result is cleaned up and given
 * its provenance.
 * The prompt and the roles stay with the style's own composer.
 */
@Component
class TaggedScriptComposer(
    private val appProperties: AppProperties,
    private val scriptGenerator: AgentScriptGenerator,
    private val varietyPicker: PromptVarietyPicker,
    private val topicOrderExtractor: TopicOrderExtractor
) {

    private val log = LoggerFactory.getLogger(javaClass)

    suspend fun compose(request: TaggedComposeRequest): CompositionResult {
        val (kind, roles, articles, podcast, model, context, prompt) = request
        log.info("[LLM] Composing {} from {} articles for podcast '{}' ({})", kind, articles.size, podcast.name, podcast.id)

        val (result, elapsed) = measureTimedValue {
            val generated = scriptGenerator.generate(request)
            val extraction = topicOrderExtractor.extract(generated.rawScript)
            val usage = generated.usage
            CompositionResult(
                script = cleanUpComposedScript(extraction.script, roles),
                usage = usage,
                topicOrder = extraction.topicOrder,
                provenance = EvaluationRunProvenance.of(
                    context = context,
                    prompt = prompt,
                    composeModel = model.model,
                    temperature = resolveTemperature(podcast, appProperties),
                    variety = varietyPicker.pick(podcast.id, context.episodeDate),
                    usage = usage
                )
            )
        }

        log.info("[LLM] {} composed for podcast '{}' ({}) — {} words in {}", kind.replaceFirstChar { it.uppercase() }, podcast.name, podcast.id, result.script.split("\\s+".toRegex()).size, elapsed)
        return result
    }
}
