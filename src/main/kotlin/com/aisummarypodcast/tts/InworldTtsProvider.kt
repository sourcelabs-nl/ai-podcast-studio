package com.aisummarypodcast.tts

import com.aisummarypodcast.store.PodcastStyle
import io.github.resilience4j.kotlin.retry.executeSuspendFunction
import io.github.resilience4j.retry.RetryRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.ResourceAccessException
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

private data class ChunkWork(val voiceId: String, val text: String)

private data class SynthesisOutput(val audio: List<AudioChunk>, val characters: Int)

@Component
class InworldTtsProvider(
    private val apiClient: InworldApiClient,
    private val retryRegistry: RetryRegistry
) : TtsProvider {

    private val log = LoggerFactory.getLogger(javaClass)

    // 1900 rather than the API's 2000 limit, leaving room for a re-emitted steering instruction
    override val maxChunkSize: Int = 1900

    companion object {
        const val DEFAULT_MODEL = "inworld-tts-2"
        private const val DEFAULT_TEMPERATURE = 0.8
        private const val MAX_CONCURRENCY = 5

        /** The narrowest of Inworld's delivery modes, used for chunks that carry an IPA phoneme. */
        private const val STABLE_DELIVERY_MODE = "STABLE"

        /** Bounds on `synthesisContext.previousRequests`: enough for continuity, small enough to stay cheap. */
        private const val MAX_CONTEXT_REQUESTS = 3
        private const val MAX_CONTEXT_CHARS = 2000

        private val CORE_GUIDELINES = $$"""
            |The TTS engine supports rich expressiveness markup:
            |- Non-verbal tags: [sigh], [laugh], [breathe], [cough], [clear throat], [yawn] — use sparingly for natural effect. NEVER open a sentence or a turn with [laugh]: a laugh before any words sounds forced. Put it right after the funny words, before the closing punctuation ("that is absurd [laugh].") or as the last thing in a turn. Spell them exactly as written; an unrecognised name is read as a delivery instruction instead of a sound
            |- Emphasis: use *word* (single asterisks) for stressed words, or write a whole word or a single syllable in CAPS for stronger stress (e.g. "that is ABSOLUTELY right", "AbsoLUTEly"). NEVER use **double asterisks** — the TTS engine will read the asterisk characters aloud
            |- Pacing: use ellipsis (...) for trailing pauses, exclamation marks for excitement
            |- Deliberate pauses: for a beat between segments use an SSML break tag such as <break time="1s" />. Use at most a handful per script (the engine honours 20 per request, each at most 10 seconds), and do not put one at a paragraph break, where the pause already exists
            |- Delivery direction: you may open a speaker turn or a new segment with ONE short English instruction in square brackets, e.g. [warm and conversational]. Put it at the very start, use at most one per turn, keep it consistent with what is being said, and write [reset] to return to neutral delivery. A direction may adjust warmth, energy or brightness; it must NEVER ask for a slower read, nor for a delivery that removes expression or makes the turn harder to hear. Do not use [measured], [slowly], [deliberate], [unhurried], [deadpan], [monotone], [robotic], [whispering] or the like — the engine obeys them literally and the turn comes out slow or sounding broken
            |- NEVER put a delivery direction on a speaker's very first turn. That turn is synthesized with no preceding audio in that voice to anchor it, so the engine over-commits to the cue: [with quiet awe] makes the cold open sound like a hushed bedtime story, and [measured and clear] stretches the reply into a crawl. Let the first words of each speaker carry the tone themselves
            |Text formatting rules:
            |- Write all numbers, dates, currencies, and symbols in fully spoken form (e.g. "twenty twenty-six" not "2026", "five thousand dollars" not "$5,000", "ten percent" not "10%")
            |- Acronyms: expand an acronym on first use, then use the short form. Write the short form as a word when it is pronounceable (NASA, GPT) and spell it out letter by letter when it is not (A-P-I, L-L-M) — automatic normalization does not cover domain acronyms
            |- NEVER use markdown formatting (headers, bold, bullet points, links) — write everything as natural spoken sentences
            |- Use natural contractions throughout (don't, we're, it's, they've) for spoken naturalness
            |- Always end sentences with proper punctuation (period, question mark, or exclamation mark) — the TTS engine uses these for pacing""".trimMargin()

        private val CASUAL_ADDITION = """
            |- Use natural filler words (uh, um, well, you know) to sound conversational and human""".trimMargin()

        private val FORMAL_ADDITION = """
            |- Avoid filler words (uh, um, well, you know) and minimize non-verbal tags — keep delivery clean and professional""".trimMargin()
    }

    override fun scriptGuidelines(style: PodcastStyle, pronunciations: Map<String, String>): String {
        val styleSpecific = when (style) {
            PodcastStyle.CASUAL, PodcastStyle.DEEP_DIVE, PodcastStyle.DIALOGUE, PodcastStyle.INTERVIEW -> CASUAL_ADDITION
            PodcastStyle.EXECUTIVE_SUMMARY, PodcastStyle.NEWS_BRIEFING -> FORMAL_ADDITION
            else -> ""
        }
        val base = if (styleSpecific.isNotEmpty()) "$CORE_GUIDELINES\n$styleSpecific" else CORE_GUIDELINES
        if (pronunciations.isEmpty()) return base
        val pronunciationGuide = buildString {
            appendLine()
            appendLine("Pronunciation Guide:")
            appendLine("On EVERY occurrence of each term below, REPLACE the word with its IPA phoneme notation (e.g. write /jɑrnoː/ instead of Jarno). Do NOT write both the word and the phoneme — only the phoneme.")
            appendLine("IMPORTANT: Place the IPA phoneme naturally in the sentence flow. Do NOT add commas, pauses, or extra punctuation around the phoneme. When addressing someone by name (vocative), place the name at the START of the sentence so the comma follows naturally. Wrong: \"you teased, /jɑrnoː/, because\" — Right: \"you teased /jɑrnoː/ because\". Wrong: \"What do you think, /jɑrnoː/?\" — Right: \"/jɑrnoː/, what do you think?\".")
            appendLine("CRITICAL: ONLY use IPA notation for the exact terms listed below. Do NOT invent or add IPA pronunciation for ANY other words. If a word is not in the list below, write it normally.")
            for ((term, ipa) in pronunciations) {
                appendLine("- $term → $ipa")
            }
        }.trimEnd()
        return "$base\n$pronunciationGuide"
    }

    override suspend fun generate(request: TtsRequest): TtsResult {
        val modelId = request.ttsSettings["model"] ?: DEFAULT_MODEL
        val deliveryMode = request.ttsSettings["deliveryMode"]?.takeIf { it.isNotBlank() }?.uppercase()
        val options = InworldSynthesisOptions(
            speed = request.ttsSettings["speed"]?.toDoubleOrNull(),
            // deliveryMode replaces temperature on TTS-2 — only default temperature when deliveryMode is unset
            temperature = if (deliveryMode != null) request.ttsSettings["temperature"]?.toDoubleOrNull()
                          else request.ttsSettings["temperature"]?.toDoubleOrNull() ?: DEFAULT_TEMPERATURE,
            deliveryMode = deliveryMode,
            enhanceGeneration = request.ttsSettings["enhanceGeneration"]?.toBooleanStrictOrNull(),
            language = request.language.takeIf { it.isNotBlank() }
        )
        val style = inferStyle(request)

        return if (style == PodcastStyle.DIALOGUE || style == PodcastStyle.INTERVIEW) {
            generateDialogue(request, modelId, options)
        } else {
            generateMonologue(request, modelId, options)
        }
    }

    private suspend fun generateMonologue(request: TtsRequest, modelId: String, options: InworldSynthesisOptions): TtsResult {
        val voiceId = request.ttsVoices["default"]
            ?: throw IllegalStateException("Inworld TTS requires a 'default' voice in ttsVoices")

        val chunks = prepareChunks(request.script, modelId, isSpeakerOpening = true)
        log.info("Generating Inworld TTS audio for {} chunks in parallel (voice: {}, model: {}, options: {})", chunks.size, voiceId, modelId, options)

        val audioChunks = synthesizeAll(request, chunks.map { ChunkWork(voiceId, it) }, modelId, options)

        return TtsResult(
            audioChunks = audioChunks.audio,
            totalCharacters = audioChunks.characters,
            model = modelId
        )
    }

    private suspend fun generateDialogue(request: TtsRequest, modelId: String, options: InworldSynthesisOptions): TtsResult {
        val turns = DialogueScriptParser.parse(request.script)
        if (turns.isEmpty()) {
            throw IllegalStateException("Dialogue script produced no speaker turns")
        }

        // Flatten all turn chunks into a single indexed list for full parallel generation
        val opened = mutableSetOf<String>()
        val allChunks = turns.flatMapIndexed { index, turn ->
            val voiceId = request.ttsVoices[turn.role]
                ?: throw IllegalStateException(
                    "No voice configured for role '${turn.role}'. Available roles: ${request.ttsVoices.keys.joinToString()}"
                )
            val turnChunks = prepareChunks(turn.text, modelId, isSpeakerOpening = opened.add(turn.role))
            log.info("Inworld dialogue turn {}/{} (role: {}, {} chunks, {} chars)", index + 1, turns.size, turn.role, turnChunks.size, turn.text.length)
            turnChunks.map { chunk -> ChunkWork(voiceId, chunk) }
        }

        log.info("Generating Inworld dialogue: {} total chunks in parallel, model: {}, options: {}", allChunks.size, modelId, options)

        val audioChunks = synthesizeAll(request, allChunks, modelId, options)

        return TtsResult(
            audioChunks = audioChunks.audio,
            totalCharacters = audioChunks.characters,
            model = modelId
        )
    }

    /**
     * Generates every chunk concurrently. Each request carries the text of the chunks that precede it
     * as `synthesisContext`, which is known up front because the whole script is chunked before
     * generation starts — so context costs no parallelism.
     */
    private suspend fun synthesizeAll(
        request: TtsRequest, work: List<ChunkWork>, modelId: String, options: InworldSynthesisOptions
    ): SynthesisOutput {
        val texts = work.map { it.text }
        val totalCharacters = AtomicInteger(0)
        // Chunks finish out of order, so progress counts completions rather than the chunk index.
        val completed = AtomicInteger(0)
        val semaphore = Semaphore(MAX_CONCURRENCY)
        val audio = withContext(Dispatchers.IO) {
            work.mapIndexed { index, chunk ->
                async {
                    semaphore.withPermit {
                        log.info("Generating Inworld TTS chunk {}/{} ({} chars)", index + 1, work.size, chunk.text.length)
                        val chunkOptions = options.copy(
                            previousRequests = contextWindow(texts.subList(0, index)),
                            deliveryMode = deliveryModeFor(chunk.text, options.deliveryMode)
                        )
                        val response = synthesizeWithRetry(request.userId, chunk.voiceId, chunk.text, modelId, chunkOptions)
                        totalCharacters.addAndGet(response.processedCharactersCount)
                        request.progress?.onChunkCompleted(completed.incrementAndGet(), work.size)
                        AudioChunk(chunk.voiceId, Base64.getDecoder().decode(response.audioContent))
                    }
                }
            }.awaitAll()
        }
        return SynthesisOutput(audio, totalCharacters.get())
    }

    /**
     * Post-processes, chunks, and keeps any steering instruction alive across the chunk splices.
     *
     * @param isSpeakerOpening true for the monologue script and for each role's first dialogue turn,
     *   whose first chunk is synthesized with no preceding audio in that voice to anchor it.
     *   `synthesisContext` carries the preceding *text* but nothing that speaker has said, so a
     *   delivery instruction lands unanchored and dominates the read: `[measured and clear]` on the
     *   expert's opening reply in episode 210 stretched a 474-character turn from 21.8 to 26.9
     *   seconds. The instruction is dropped from that chunk alone — re-emission has already carried
     *   it onto the chunks that follow.
     */
    private fun prepareChunks(text: String, modelId: String, isSpeakerOpening: Boolean): List<String> {
        val supportsSteering = InworldSteering.supportsSteering(modelId)
        val processed = InworldScriptPostProcessor.process(text, retainSteeringInstructions = supportsSteering)
        val chunks = TextChunker.chunk(processed, maxChunkSize)
        val steered = if (supportsSteering) InworldSteering.reemitInstructions(chunks) else chunks
        if (!isSpeakerOpening || steered.isEmpty()) return steered
        return steered.mapIndexed { index, chunk ->
            if (index == 0) InworldScriptPostProcessor.stripLeadingInstruction(chunk) else chunk
        }
    }

    /**
     * The delivery mode for one chunk: `STABLE` when the chunk carries an IPA phoneme span, and the
     * podcast's configured mode otherwise.
     *
     * A phoneme span is not prose, it is an instruction the engine has to follow exactly, and a wide
     * delivery mode samples around it. On `CREATIVE`, the widest mode Inworld offers, three of eight
     * identical requests for `and I'm /jɑrnoː/` came back with the name mangled; the same eight on
     * `STABLE` were all correct. Narrowing only the chunks that need it keeps the rest of the episode
     * at the expressiveness the podcast was configured for.
     *
     * A podcast that sets no delivery mode is left alone: its requests carry a temperature instead,
     * and introducing a mode here would silently discard it.
     */
    private fun deliveryModeFor(text: String, configured: String?): String? =
        if (configured != null && TtsScriptSanitizer.containsPhoneme(text)) STABLE_DELIVERY_MODE else configured

    /** The most recent preceding texts that fit within both bounds, oldest first. */
    private fun contextWindow(preceding: List<String>): List<String> {
        val window = ArrayDeque<String>()
        var budget = MAX_CONTEXT_CHARS
        for (text in preceding.asReversed()) {
            if (window.size >= MAX_CONTEXT_REQUESTS || text.length > budget) break
            window.addFirst(text)
            budget -= text.length
        }
        return window.toList()
    }

    /**
     * Synthesises one chunk, retrying the transient Inworld faults listed under
     * `resilience4j.retry.instances.inworld-tts.retry-exceptions`: rate limits, I/O failures
     * (connection reset, timeout) and upstream 5xx. Anything else fails immediately.
     */
    private suspend fun synthesizeWithRetry(
        userId: String, voiceId: String, text: String, modelId: String, options: InworldSynthesisOptions
    ): InworldSpeechResponse =
        retryRegistry.retry("inworld-tts").executeSuspendFunction {
            apiClient.synthesizeSpeech(userId, voiceId, text, modelId, options)
        }

    private fun inferStyle(request: TtsRequest): PodcastStyle? {
        // If ttsVoices has roles other than "default", it's a dialogue/interview style
        val roles = request.ttsVoices.keys
        return when {
            roles.contains("interviewer") && roles.contains("expert") -> PodcastStyle.INTERVIEW
            roles.size > 1 && !roles.all { it == "default" } -> PodcastStyle.DIALOGUE
            else -> null
        }
    }
}
