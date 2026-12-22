package com.aisummarypodcast.source

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.springframework.stereotype.Component

@Component
class ContentExtractor {

    fun extract(document: Document): String {
        // Hidden elements go first, so hidden text cannot decide which block is chosen below.
        removeHidden(document)

        // Try <article> tag first
        val article = document.selectFirst("article")
        if (article != null) {
            return cleanText(article)
        }

        // Fall back to the largest text-containing block
        val candidates = document.select("div, section, main")
        val best = candidates.maxByOrNull { it.text().length }

        return if (best != null) cleanText(best) else document.body()?.text().orEmpty()
    }

    /** The text a reader sees in an HTML fragment, such as a feed item's body or title. */
    fun visibleText(html: String): String {
        val document = Jsoup.parse(html)
        removeHidden(document)
        return document.text()
    }

    private fun cleanText(element: Element): String {
        // Remove navigation, headers, footers, sidebars, scripts, styles
        element.select("nav, header, footer, aside, script, style, .nav, .menu, .sidebar, .footer, .header").remove()
        return element.text().trim()
    }

    /**
     * Removes elements a browser does not show. A page or feed can hide instructions aimed at the
     * LLM in them: invisible to a person checking the source, but part of the extracted text.
     *
     * This covers the common markup and inline-style forms only. Text hidden through a stylesheet
     * rule, off-screen positioning, clipping or matching colours still gets through.
     *
     * The page itself stays: some sites hide `body` until their script has run.
     */
    private fun removeHidden(element: Element) {
        element.select(HIDDEN_ELEMENTS).filterNot { it.normalName() in PAGE_ROOTS }.forEach { it.remove() }
    }

    private companion object {
        val PAGE_ROOTS = setOf("html", "body")

        const val HIDDEN_ELEMENTS =
            "noscript, template, [hidden], [aria-hidden=true], " +
                "[style~=(?i)display\\s*:\\s*none], [style~=(?i)visibility\\s*:\\s*hidden], " +
                "[style~=(?i)(^|;)\\s*opacity\\s*:\\s*0(\\.0+)?\\s*(;|$)], " +
                "[style~=(?i)(^|;)\\s*font-size\\s*:\\s*0(\\.0+)?[a-z%]*\\s*(;|$)]"
    }
}
