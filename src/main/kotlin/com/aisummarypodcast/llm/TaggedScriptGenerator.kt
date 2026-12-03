package com.aisummarypodcast.llm

/**
 * How a speaker-tagged script is generated from its compose prompt. The regular compose call
 * validates speaker tags in [RoleTagValidationAdvisor]; the graph sandbox plugs in a compose agent
 * that validates in a graph loop. Either returns a script that passed validation, or throws.
 */
fun interface TaggedScriptGenerator {
    suspend fun generate(request: TaggedComposeRequest): GeneratedScript
}

/** A validated raw script and the usage of every model call it took, rejected attempts included. */
data class GeneratedScript(val rawScript: String, val usage: TokenUsage)
