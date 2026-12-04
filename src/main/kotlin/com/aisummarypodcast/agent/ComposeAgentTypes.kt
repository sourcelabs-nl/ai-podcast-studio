package com.aisummarypodcast.agent

import com.aisummarypodcast.llm.TagProblem

/** A message for the compose agent to answer: the compose prompt first, then a correction. */
data class ComposeTurn(val message: String, val attempt: Int)

/** The script the model wrote on [attempt] (0 for the first). */
data class ScriptDraft(val text: String, val attempt: Int)

/** A draft and its speaker-tag problem, null when the script is usable. */
data class CheckedDraft(val text: String, val attempt: Int, val problem: TagProblem?)
