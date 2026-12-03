package com.aisummarypodcast.llm

/** Corrections after the first compose attempt, shared by both compose paths so they cannot drift. */
const val MAX_RETRIES = 2

/**
 * A speaker-tag problem in a composed script: [summary] for the log, [correction] for the model.
 */
data class TagProblem(val summary: String, val correction: String)

/**
 * The speaker-tag checks of a multi-speaker script, shared by [RoleTagValidationAdvisor] (the
 * regular compose call) and the graph sandbox's compose agent. See the advisor for why each check
 * exists and which episode it comes from.
 */
class RoleTagValidator(
    private val allowedRoles: Set<String>,
    private val topicOrderExtractor: TopicOrderExtractor
) {

    /**
     * The validation problem with [text], or null when it is a usable multi-speaker script.
     *
     * A wrong tag is reported ahead of a missing one: a response carrying only `<function_results>`
     * satisfies both checks, and naming the offending tag gives the model more to correct than
     * telling it the script is untagged.
     */
    fun validate(text: String): TagProblem? {
        val invalidRoles = findInvalidRoles(text)
        if (invalidRoles.isNotEmpty()) {
            return TagProblem(
                summary = "produced invalid speaker tag(s) ${invalidRoles.joinToString { "<$it>" }}",
                correction = "Your response used the invalid speaker tag(s): " +
                    "${invalidRoles.joinToString { "<$it>" }}. The ONLY valid speaker tags are: " +
                    "${allowedRoles.joinToString { "<$it>" }}. Rewrite the ENTIRE script using only these tags, " +
                    "with no other tags or text outside them."
            )
        }

        if (!hasSpeakerTag(text)) {
            return TagProblem(
                summary = "produced a script with no speaker tags",
                correction = "Your response contained no speaker tags at all. Every line of spoken " +
                    "text must sit inside a speaker tag, and the ONLY valid tags are: " +
                    "${allowedRoles.joinToString { "<$it>…</$it>" }}. Rewrite the ENTIRE script with " +
                    "each turn wrapped in one of these tags, with no text outside them."
            )
        }

        // What the pipeline will actually store, so a repairable fault is not re-prompted. The
        // topic-order block is stripped first, as the composers do, or the clean-up reports it as
        // discarded untagged text on every script.
        val cleaned = cleanUpComposedScript(topicOrderExtractor.extract(text).script, allowedRoles)
        val structureProblem = findTurnStructureProblem(cleaned, allowedRoles)
            ?: return findMissingSpeakersProblem(cleaned)

        return TagProblem(
            summary = "produced a script whose speaker tags do not pair up ($structureProblem)",
            correction = "Your response has a speaker-tag structure error: $structureProblem. " +
                "Every turn must be a matching pair, opened with <role> and closed with the SAME " +
                "</role>, with no turn left unclosed and no turn opened inside another. The only " +
                "valid roles are: ${allowedRoles.joinToString { "<$it>…</$it>" }}. Rewrite the " +
                "ENTIRE script with every turn correctly opened and closed."
        )
    }

    /**
     * Rejects a script in which fewer than two speakers ever talk. Episode 280 shipped as a single
     * `<expert>` turn in which the model asked for "the original script": correctly tagged and
     * correctly paired, so every other check passed and a 10-second refusal was voiced and
     * published. A real dialogue or interview always has at least two speakers taking turns.
     */
    private fun findMissingSpeakersProblem(cleaned: String): TagProblem? {
        val speakers = SPEAKER_TURN_PATTERN.findAll(cleaned).map { it.groupValues[1] }.toSet()
        val required = minOf(MIN_SPEAKERS, allowedRoles.size)
        if (speakers.size >= required) return null

        return TagProblem(
            summary = "produced a script with only ${speakers.size} speaker(s)",
            correction = "Your response is not a usable episode script: only ${speakers.size} speaker(s) " +
                "talk in it. Write the COMPLETE episode script from the source material in the first " +
                "message, as a conversation in which the speakers ${allowedRoles.joinToString { "<$it>" }} " +
                "take turns, with every turn wrapped in its speaker tag."
        )
    }

    /**
     * Reports whether the script uses the speaker-tag format at all, by looking for an opener of
     * any allowed role. Deliberately accepts a square-bracketed opener (`[expert]`) and an opener
     * with no matching closer: [normalizeSquareBracketSpeakerTags] recovers the former downstream
     * and [closeUnterminatedFinalTurn] the latter, so treating either as "no tags" would retry a
     * script the pipeline can already use.
     */
    private fun hasSpeakerTag(text: String): Boolean =
        allowedRoles.any { text.contains("<$it>") || text.contains("[$it]") }

    private fun findInvalidRoles(text: String): Set<String> =
        SPEAKER_TURN_PATTERN.findAll(text)
            .map { it.groupValues[1] }
            .filterNot { it in allowedRoles }
            .toSet()

    private companion object {
        const val MIN_SPEAKERS = 2
    }
}
