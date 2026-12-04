package com.aisummarypodcast.research

/** The sources the research agent found and the number of web searches it issued. */
data class WebResearchResult(val sources: List<BackgroundSource>, val searchCalls: Int)
