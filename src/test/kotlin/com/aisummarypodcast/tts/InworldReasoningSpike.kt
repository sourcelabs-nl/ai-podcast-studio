package com.aisummarypodcast.tts

import io.mockk.mockk
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/**
 * SPIKE, not a test: re-synthesises chunks of a stored dialogue script exactly the way
 * InworldTtsProvider does (same parsing, post-processing, chunking, steering, delivery modes,
 * context window, body and concatenation), once per variant below. Only runs when
 * INWORLD_SPIKE_SCRIPT points at a script file. INWORLD_SPIKE_CHUNKS (1-based, comma separated)
 * limits it to a few fragments. Delete after the comparison.
 */
class InworldReasoningSpike {

    private data class Variant(val name: String, val deliveryMode: String, val reasoningContext: Map<String, String>?)

    private val mapper = JsonMapper.builder().build()
    private val http = HttpClient.newHttpClient()

    // Settings of "The Daily Agentic AI Podcast" as returned by the API
    private val modelId = "inworld-tts-2"
    private val voices = mapOf("interviewer" to "Jason", "expert" to "default-d72yctqilteqtnqqfnad-q__design-voice-6a039c70")
    private val options = InworldSynthesisOptions(speed = 1.0, temperature = 0.7, deliveryMode = "CREATIVE", enhanceGeneration = true, language = "en")

    private val roleContext = mapOf(
        "interviewer" to "Host of The Daily Agentic AI Podcast, a daily English-language tech news show. " +
            "Curious, warm and sharp interviewer who frames each story and asks the expert pointed follow-up questions. " +
            "Conversational, not theatrical.",
        "expert" to "Expert guest on The Daily Agentic AI Podcast, a daily English-language tech news show. " +
            "Knowledgeable and calm, explains AI news to a technical audience with measured enthusiasm and occasional dry skepticism. " +
            "Conversational, not theatrical."
    )

    private val strictRules = " Keep any direction small and natural, the way a real podcast host talks to a colleague. " +
        "Never cast a character or a comparison (no 'like a ...'). Plain explanation stays neutral and at normal pace; " +
        "only genuine surprise, humour or emphasis gets colour, and then subtly."

    private val strictContext = mapOf(
        "interviewer" to "Host of a daily English-language AI news podcast, talking with an expert guest." + strictRules,
        "expert" to "Expert guest on a daily English-language AI news podcast, explaining news to a technical audience." + strictRules
    )

    private val variants = listOf(
        Variant("a-baseline-creative", "CREATIVE", null),
        Variant("b-reasoning-old-creative", "CREATIVE", roleContext),
        Variant("c-reasoning-strict-creative", "CREATIVE", strictContext),
        Variant("d-reasoning-strict-balanced", "BALANCED", strictContext)
    )

    @Test
    fun `synthesize script with reasoning variants`() {
        val scriptPath = System.getenv("INWORLD_SPIKE_SCRIPT")
        assumeTrue(scriptPath != null, "INWORLD_SPIKE_SCRIPT not set")
        val outputDir = Path.of(scriptPath).parent
        val selected = System.getenv("INWORLD_SPIKE_CHUNKS")?.split(",")?.map { it.trim().toInt() - 1 }?.toSet()
        val token = Base64.getEncoder().encodeToString(
            "${System.getenv("INWORLD_AI_JWT_KEY")}:${System.getenv("INWORLD_AI_JWT_SECRET")}".toByteArray()
        )

        val turns = DialogueScriptParser.parse(Files.readString(Path.of(scriptPath)))
        val opened = mutableSetOf<String>()
        val work = turns.flatMap { turn ->
            prepareChunks(turn.text, isSpeakerOpening = opened.add(turn.role)).map { Triple(turn.role, voices.getValue(turn.role), it) }
        }
        val texts = work.map { it.third }
        val indices = work.indices.filter { selected == null || it in selected }
        val client = InworldApiClient(mockk(), mockk())

        for (variant in variants) {
            val log = StringBuilder()
            val audio = indices.map { index ->
                val (role, voiceId, text) = work[index]
                val chunkOptions = options.copy(
                    previousRequests = contextWindow(texts.subList(0, index)),
                    deliveryMode = if (TtsScriptSanitizer.containsPhoneme(text)) "STABLE" else variant.deliveryMode
                )
                val body = client.buildSynthesisBody(voiceId, text, modelId, chunkOptions).toMutableMap()
                if (variant.reasoningContext != null) {
                    @Suppress("UNCHECKED_CAST")
                    val context = (body["synthesisContext"] as? Map<String, Any>).orEmpty()
                    body["synthesisContext"] = context +
                        mapOf("reasoning" to "REASONING_ON", "reasoningContext" to variant.reasoningContext.getValue(role))
                }

                val response = post(token, body)
                val instruction = response["reasoningInstruction"] as? String
                val line = "${variant.name} chunk ${index + 1} [$role] -> ${instruction ?: "(no instruction)"}"
                println(line)
                log.appendLine(line).appendLine("    text: ${text.take(160)}")
                AudioChunk(voiceId, Base64.getDecoder().decode(response["audioContent"] as String))
            }
            val output = outputDir.resolve("ep308-fragments-${variant.name}.mp3")
            Files.writeString(outputDir.resolve("ep308-fragments-${variant.name}.txt"), log)
            AudioConcatenator().concatenate(audio, output)
            println("Written: $output")
        }
    }

    private fun post(token: String, body: Map<String, Any>): Map<*, *> {
        val request = HttpRequest.newBuilder(URI.create("https://api.inworld.ai/tts/v1/voice"))
            .header("Authorization", "Basic $token")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
            .build()
        repeat(4) { attempt ->
            val response = http.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() == 200) return mapper.readValue(response.body(), Map::class.java)
            println("HTTP ${response.statusCode()} (attempt ${attempt + 1}): ${response.body().take(300)}")
            if (response.statusCode() != 429 && response.statusCode() < 500) error("Inworld rejected the request")
            Thread.sleep(2000L * (attempt + 1))
        }
        error("Inworld kept failing")
    }

    // Copies of InworldTtsProvider's private helpers, so chunks match production exactly
    private fun prepareChunks(text: String, isSpeakerOpening: Boolean): List<String> {
        val processed = InworldScriptPostProcessor.process(text, retainSteeringInstructions = true)
        val steered = InworldSteering.reemitInstructions(TextChunker.chunk(processed, 1900))
        if (!isSpeakerOpening || steered.isEmpty()) return steered
        return steered.mapIndexed { index, chunk -> if (index == 0) InworldScriptPostProcessor.stripLeadingInstruction(chunk) else chunk }
    }

    private fun contextWindow(preceding: List<String>): List<String> {
        val window = ArrayDeque<String>()
        var budget = 2000
        for (text in preceding.asReversed()) {
            if (window.size >= 3 || text.length > budget) break
            window.addFirst(text)
            budget -= text.length
        }
        return window.toList()
    }
}
