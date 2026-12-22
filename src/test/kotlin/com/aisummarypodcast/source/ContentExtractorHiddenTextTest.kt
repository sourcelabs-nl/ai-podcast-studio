package com.aisummarypodcast.source

import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContentExtractorHiddenTextTest {

    private val extractor = ContentExtractor()

    private val hiddenElements = """
        <div style="display:none">HIDDEN-1</div>
        <p style="color:red; DISPLAY : none ;">HIDDEN-2</p>
        <span style="visibility:hidden">HIDDEN-3</span>
        <p hidden>HIDDEN-4</p>
        <span aria-hidden="true">HIDDEN-5</span>
        <noscript>HIDDEN-6</noscript>
        <template>HIDDEN-7</template>
        <span style="opacity: 0;">HIDDEN-8</span>
        <span style="font-size:0px">HIDDEN-9</span>
    """

    @Test
    fun `hidden elements inside an article are dropped`() {
        val document = Jsoup.parse("<html><body><article><p>Visible text.</p>$hiddenElements</article></body></html>")

        val text = extractor.extract(document)

        assertTrue(text.contains("Visible text."))
        assertFalse(text.contains("HIDDEN"), "hidden text leaked: $text")
    }

    @Test
    fun `hidden text cannot decide which block is chosen`() {
        val padding = "x".repeat(5_000)
        val document = Jsoup.parse(
            """
            <html><body>
              <div><p>The real article, which a reader sees.</p></div>
              <div><p>Short.</p><div style="display:none">$padding</div></div>
            </body></html>
            """.trimIndent()
        )

        assertEquals("The real article, which a reader sees.", extractor.extract(document))
    }

    @Test
    fun `a page that hides its body until a script runs keeps its text`() {
        val document = Jsoup.parse("""<html><body style="display:none"><article>The article.</article></body></html>""")

        assertEquals("The article.", extractor.extract(document))
    }

    @Test
    fun `visibleText strips markup and hidden elements from a fragment`() {
        val text = extractor.visibleText("<p>Visible <b>body</b>.</p>$hiddenElements")

        assertEquals("Visible body.", text)
    }

    @Test
    fun `elements that are not hidden stay`() {
        val document = Jsoup.parse("""<html><body><article><p style="display:block">Shown.</p><span aria-hidden="false">Also shown.</span> <span style="opacity:0.5">Faded.</span> <span style="font-size:10px">Small.</span></article></body></html>""")

        assertEquals("Shown. Also shown. Faded. Small.", extractor.extract(document))
    }
}
