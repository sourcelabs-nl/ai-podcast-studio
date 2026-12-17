package com.aisummarypodcast.tts

import org.slf4j.LoggerFactory

object InworldScriptPostProcessor {

    private val log = LoggerFactory.getLogger(InworldScriptPostProcessor::class.java)

    /** Sound names Inworld documents. An unrecognised name is reinterpreted as a steering instruction. */
    private val SOUND_TAGS = setOf("sigh", "laugh", "breathe", "cough", "clear throat", "yawn")

    /**
     * Near-misses the composer reaches for, mapped to the documented name they meant.
     *
     * A tag outside [SOUND_TAGS] is not ignored: it becomes a steering instruction, which governs the
     * whole rest of the turn and is re-emitted onto every later chunk of it. So `[laughs]` does not
     * cost a laugh, it asks for the turn to be *read* laughing. Episode 207 shipped three of these
     * (`[laughs]` twice, `[chuckles]` once) from a composer that had produced correct `[laugh]` tags
     * on another model, so the plural is a spelling slip rather than a different intent, and folding
     * it onto the documented name is closer to what was asked for than a turn-long mood.
     */
    private val SOUND_TAG_ALIASES = mapOf(
        "laughs" to "laugh",
        "laughing" to "laugh",
        "laughter" to "laugh",
        "chuckle" to "laugh",
        "chuckles" to "laugh",
        "chuckling" to "laugh",
        "sighs" to "sigh",
        "sighing" to "sigh",
        "breathes" to "breathe",
        "breathing" to "breathe",
        "breath" to "breathe",
        "coughs" to "cough",
        "coughing" to "cough",
        "clears throat" to "clear throat",
        "throat clear" to "clear throat",
        "yawns" to "yawn",
        "yawning" to "yawn",
    )

    /**
     * Instruction words asking for a delivery that removes expression or reduces audibility. The
     * engine obeys a steering instruction literally, so these are dropped rather than forwarded.
     *
     * `[deadpan]` on an expert turn a quarter of the way into episode 194 produced some 25 seconds
     * of flat, expressionless delivery that a listener noticed. Every other cue the composer has
     * produced across recent episodes added warmth or energy — warm and conversational, playful,
     * bright and quick, with quiet awe — so the mechanism is sound and only the vocabulary needed a
     * floor.
     *
     * Stripping is deliberately the safe direction: the turn falls back to neutral delivery, which
     * is never wrong, so a false positive costs a little colour while a false negative costs part of
     * an episode. `flat` is listed on that basis, even though it could appear in a benign phrase.
     */
    private val FLATTENING_INSTRUCTION_WORDS = setOf(
        "deadpan", "monotone", "monotonous", "flat", "flatly",
        "robotic", "robotically", "mechanical", "mechanically",
        "emotionless", "emotionlessly", "expressionless", "lifeless", "lifelessly",
        "dull", "dully", "bored", "boredly", "disinterested", "uninterested",
        "whisper", "whispers", "whispering", "whispered",
        "mutter", "muttering", "muttered", "mumble", "mumbling", "mumbled",
        "shout", "shouting", "shouted", "scream", "screaming", "yell", "yelling",
    )

    /**
     * Instruction words asking for a slower read. The engine obeys these across the whole turn, so a
     * single word stretches a paragraph well past the pace of the turns around it.
     *
     * `[measured and clear]` on a 601-character expert turn in the middle of episode 208 was
     * synthesised four times at 45.6 to 47.9 seconds against 35.6 to 36.7 seconds for the same text
     * without it: 27% slower, with no overlap between the two sets of samples. Anchoring does not
     * soften it, so unlike the unanchored-opening problem this cannot be solved by position.
     *
     * A cue that adds warmth, energy or brightness is unaffected; only the pace-reducing vocabulary
     * is dropped.
     */
    private val PACE_REDUCING_INSTRUCTION_WORDS = setOf(
        "measured", "measuredly", "slow", "slowly", "slower",
        "deliberate", "deliberately", "unhurried", "unhurriedly",
        "leisurely", "languid", "languidly", "ponderous", "ponderously",
        "plodding", "sluggish", "sluggishly", "halting", "haltingly",
        "drawl", "drawled", "drawling",
    )

    /** Splits an instruction into comparable words; the match is per word, not per substring. */
    private val INSTRUCTION_WORDS = Regex("[^A-Za-z]+")

    private val DOUBLE_ASTERISKS = Regex("\\*\\*(.+?)\\*\\*")
    private val MARKDOWN_HEADERS = Regex("(?m)^#{1,6}\\s+.*$")
    private val MARKDOWN_BULLETS = Regex("(?m)^[-*]\\s+")
    private val MARKDOWN_LINKS = Regex("\\[([^]]+)]\\([^)]+\\)")
    private val EMOJIS = Regex("[\\x{1F600}-\\x{1F64F}\\x{1F300}-\\x{1F5FF}\\x{1F680}-\\x{1F6FF}\\x{1F1E0}-\\x{1F1FF}\\x{2600}-\\x{27BF}\\x{2300}-\\x{23FF}\\x{2B50}\\x{2B55}\\x{FE0F}\\x{200D}\\x{20E3}\\x{E0020}-\\x{E007F}\\x{1F900}-\\x{1F9FF}\\x{1FA00}-\\x{1FA6F}\\x{1FA70}-\\x{1FAFF}]+")

    /** Any bracketed tag left after markdown links have been resolved. */
    internal val BRACKETED_TAG = Regex("\\[([^\\[\\]]*)]")

    /** A bracketed tag occupying the very first characters of the text. */
    private val LEADING_INSTRUCTION = Regex("^\\[([^\\[\\]]*)] ?")

    /** A steering instruction is free-form English prose, so only letters and light punctuation. */
    private val INSTRUCTION_CONTENT = Regex("[A-Za-z][A-Za-z ,'-]*")

    /**
     * A `[laugh]` that opens a sentence, optionally behind delivery instructions, with words after it.
     * The engine renders it as a laugh before anything funny has been said, which listeners hear as
     * forced and unnatural. A laugh after the funny words, or as the last thing in a turn, is kept.
     */
    private val SENTENCE_OPENING_LAUGH = Regex("(?m)(^|[.!?\u2026][\"')]*[ \\t]+)((?:\\[[^\\[\\]]*][ \\t]*)*)\\[laugh][ \\t]*(?=\\S)")

    /**
     * @param retainSteeringInstructions keep bracketed delivery instructions, which only
     *   `inworld-tts-2` understands. Other models read them aloud, so they are stripped there.
     */
    fun process(script: String, retainSteeringInstructions: Boolean = false): String {
        var result = script

        // 1. Convert **word** → *word*
        result = DOUBLE_ASTERISKS.replace(result, "*$1*")

        // 2. Strip markdown headers
        result = MARKDOWN_HEADERS.replace(result, "")

        // 3. Strip markdown bullet prefixes (keep the text)
        result = MARKDOWN_BULLETS.replace(result, "")

        // 4. Convert markdown links [text](url) → text
        result = MARKDOWN_LINKS.replace(result, "$1")

        // 5. Strip emojis
        result = EMOJIS.replace(result, "")

        // 6. Resolve bracketed tags: sounds always, instructions only where they are understood
        result = BRACKETED_TAG.replace(result) { match ->
            val tag = match.groupValues[1].trim()
            val sound = normalizeSoundName(tag)
            when {
                sound != null -> "[$sound]"
                retainSteeringInstructions && isSteeringInstruction(tag) -> {
                    if (degradesDelivery(tag)) {
                        log.warn("Dropped delivery direction [{}]: it flattens, distorts or slows the read", tag)
                        ""
                    } else {
                        match.value
                    }
                }
                else -> ""
            }
        }

        // 7. Drop a laugh that opens a sentence
        result = SENTENCE_OPENING_LAUGH.replace(result, "$1$2")

        // Clean up any resulting double spaces or blank lines
        result = result.replace(Regex(" {2,}"), " ")
        result = result.replace(Regex("\\n{3,}"), "\n\n")
        result = result.trim()

        return result
    }

    /** Returns the documented spelling of a sound name, or null when the tag is not a sound. */
    fun normalizeSoundName(tag: String): String? {
        val name = tag.trim().lowercase().replace('_', ' ')
        return if (name in SOUND_TAGS) name else SOUND_TAG_ALIASES[name]
    }

    /**
     * True when a steering instruction asks for a delivery that flattens, distorts or slows the read,
     * so it should be dropped instead of forwarded. Matches on whole words, so `[in a deadpan tone]`
     * and `[measured and clear]` are both caught.
     */
    fun degradesDelivery(tag: String): Boolean =
        tag.split(INSTRUCTION_WORDS).any {
            it.isNotEmpty() && it.lowercase().let { word ->
                word in FLATTENING_INSTRUCTION_WORDS || word in PACE_REDUCING_INSTRUCTION_WORDS
            }
        }

    /** True for a bracketed tag that Inworld would treat as a delivery instruction, including `reset`. */
    fun isSteeringInstruction(tag: String): Boolean {
        val content = tag.trim()
        return normalizeSoundName(content) == null && INSTRUCTION_CONTENT.matches(content)
    }

    /**
     * Removes a delivery instruction from the very start of [text], leaving a leading sound tag such
     * as `[laugh]` in place. Applied to the first synthesis request of a script, which has no
     * `synthesisContext` to anchor its delivery: the engine over-commits to an unanchored cue, so a
     * mood like `[with quiet awe]` turns the cold open into a hushed bedtime story.
     */
    fun stripLeadingInstruction(text: String): String {
        val trimmed = text.trimStart()
        val match = LEADING_INSTRUCTION.find(trimmed) ?: return text
        return if (isSteeringInstruction(match.groupValues[1])) trimmed.removeRange(match.range) else text
    }
}
