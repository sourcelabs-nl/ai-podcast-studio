package com.aisummarypodcast.llm

import tools.jackson.databind.json.JsonMapper
import com.aisummarypodcast.research.PreComposeResearch

import com.aisummarypodcast.research.BackgroundSource

import com.aisummarypodcast.config.AppProperties
import com.aisummarypodcast.config.BriefingProperties
import com.aisummarypodcast.config.ComposeProperties
import com.aisummarypodcast.config.LlmProperties
import com.aisummarypodcast.llm.ResolvedModel
import com.aisummarypodcast.store.Article
import com.aisummarypodcast.store.Podcast
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.chat.messages.AssistantMessage
import org.springframework.ai.chat.metadata.ChatResponseMetadata
import org.springframework.ai.chat.metadata.DefaultUsage
import org.springframework.ai.chat.model.ChatResponse
import org.springframework.ai.chat.model.Generation
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

class BriefingComposerTest {

    private val appProperties = mockk<AppProperties>().also {
        every { it.briefing } returns BriefingProperties(targetWords = 1500)
        every { it.compose } returns ComposeProperties()
        every { it.llm } returns LlmProperties()
    }
    private val modelResolver = mockk<ModelResolver>()
    private val chatClientFactory = mockk<ChatClientFactory>()
    private val varietyPicker = PromptVarietyPicker()
    private val composer = BriefingComposer(appProperties, modelResolver, chatClientFactory, varietyPicker, TopicOrderExtractor(JsonMapper.builder().build()))

    @Test
    fun `stripSectionHeaders removes Opening header line`() {
        val input = "[Opening]\nWelcome to today's briefing.\n"
        val result = composer.stripSectionHeaders(input)
        assertEquals("Welcome to today's briefing.", result)
    }

    @Test
    fun `stripSectionHeaders removes multiple header lines`() {
        val input = "[Opening]\nWelcome.\n[Transition]\nNext topic.\n[Closing]\nThat's all.\n"
        val result = composer.stripSectionHeaders(input)
        assertEquals("Welcome.\nNext topic.\nThat's all.", result)
    }

    @Test
    fun `stripSectionHeaders preserves inline bracketed text`() {
        val input = "The company [ACME Corp] announced earnings.\n"
        val result = composer.stripSectionHeaders(input)
        assertEquals("The company [ACME Corp] announced earnings.", result)
    }

    @Test
    fun `stripSectionHeaders preserves brackets within sentences`() {
        val input = "Results were mixed [see chart] for the quarter.\nOverall performance improved.\n"
        val result = composer.stripSectionHeaders(input)
        assertEquals("Results were mixed [see chart] for the quarter.\nOverall performance improved.", result)
    }

    @Test
    fun `stripSectionHeaders handles script with no headers`() {
        val input = "Welcome to today's briefing.\nHere are the top stories.\n"
        val result = composer.stripSectionHeaders(input)
        assertEquals(input.trim(), result)
    }

    @Test
    fun `extractDomain extracts domain from standard URL`() {
        assertEquals("techcrunch.com", extractDomain("https://techcrunch.com/2026/02/12/example"))
    }

    @Test
    fun `extractDomain strips www prefix`() {
        assertEquals("theverge.com", extractDomain("https://www.theverge.com/article"))
    }

    @Test
    fun `extractDomain handles URL without path`() {
        assertEquals("example.com", extractDomain("https://example.com"))
    }

    @Test
    fun `extractDomain returns original string for invalid URL`() {
        assertEquals("not-a-url", extractDomain("not-a-url"))
    }

    @Test
    fun `extractDomain handles http URL`() {
        assertEquals("blog.example.org", extractDomain("http://blog.example.org/posts/123"))
    }

    @Test
    fun `summary block includes source domain`() {
        val articles = listOf(
            Article(
                id = 1,
                sourceId = "src-1",
                title = "AI Breakthrough",
                body = "body",
                url = "https://techcrunch.com/2026/02/12/ai",
                contentHash = "hash1",
                summary = "A major AI breakthrough was announced."
            ),
            Article(
                id = 2,
                sourceId = "src-2",
                title = "New Chip",
                body = "body",
                url = "https://www.theverge.com/chip",
                contentHash = "hash2",
                summary = "A new chip was unveiled."
            )
        )

        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(articles, podcast)

        assertTrue(prompt.contains("[techcrunch.com] AI Breakthrough"))
        assertTrue(prompt.contains("[theverge.com] New Chip"))
    }

    @Test
    fun `summary block includes author when available`() {
        val articles = listOf(
            Article(
                id = 1,
                sourceId = "src-1",
                title = "AI Breakthrough",
                body = "body",
                url = "https://techcrunch.com/2026/02/12/ai",
                contentHash = "hash1",
                summary = "A major AI breakthrough was announced.",
                author = "John Smith"
            )
        )

        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(articles, podcast)

        assertTrue(prompt.contains("[techcrunch.com, by John Smith] AI Breakthrough"))
    }

    @Test
    fun `summary block omits author when null`() {
        val articles = listOf(
            Article(
                id = 1,
                sourceId = "src-1",
                title = "AI Breakthrough",
                body = "body",
                url = "https://techcrunch.com/2026/02/12/ai",
                contentHash = "hash1",
                summary = "A major AI breakthrough was announced.",
                author = null
            )
        )

        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(articles, podcast)

        assertTrue(prompt.contains("[techcrunch.com] AI Breakthrough"))
        assertFalse(prompt.contains(", by"))
    }

    private val sampleArticles = listOf(
        Article(
            id = 1, sourceId = "src-1", title = "AI News",
            body = "body", url = "https://techcrunch.com/ai",
            contentHash = "hash1", summary = "AI summary."
        )
    )


    private val sampleResearch = PreComposeResearch(
        sources = listOf(BackgroundSource("o5 reactions", "Experts weigh in on o5", "https://news.example.com/o5", "Researchers call it a step change.")),
        researchCalls = 1
    )

    private val focusMatch = PastEpisodeMatch(
        episodeId = 9, generatedAt = "2026-09-21", topics = "Claude Opus 5.5", recapSnippet = "A deep dive into Opus 5.5.", isFocusEpisode = true
    )

    @Test
    fun `buildPrompt carries past coverage as a block and names no tool`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "tech", language = "en")
        val prompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(research = PreComposeResearch(history = listOf(focusMatch))))
        assertTrue(prompt.contains("Previously covered (past episodes"))
        assertTrue(prompt.contains("2026-09-21 [focus episode]:\n${UntrustedContent.delimit("topics Claude Opus 5.5. A deep dive into Opus 5.5.")}"))
        assertTrue(prompt.contains("PREVIOUSLY COVERED:"))
        assertFalse(prompt.contains("searchPastEpisodes"))
    }

    @Test
    fun `buildPrompt omits the history guidance when nothing matched`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("WHAT COUNTS AS NEW"))
        assertFalse(prompt.contains("PREVIOUSLY COVERED:"))
        assertFalse(prompt.contains("Previously covered (past episodes"))
    }

    @Test
    fun `buildPrompt carries background research when the stage found some`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "tech", deepDiveEnabled = true)
        val prompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(research = sampleResearch))
        assertTrue(prompt.contains("DEEP DIVE"), "Expected DEEP DIVE directive in prompt")
        assertTrue(prompt.contains("Background research (web search results"))
        val source = "Experts weigh in on o5 (news.example.com, https://news.example.com/o5)\nResearchers call it a step change."
        assertTrue(prompt.contains("1.\n${UntrustedContent.delimit(source)}"))
        assertFalse(prompt.contains("webSearch"))
    }

    @Test
    fun `buildPrompt omits webSearch nudge when deepDiveEnabled is false`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "tech", deepDiveEnabled = false)
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertFalse(prompt.contains("webSearch"), "Did not expect webSearch tool in prompt when deep-dive disabled")
        assertFalse(prompt.contains("DEEP DIVE"))
    }

    @Test
    fun `buildPrompt includes language instruction for non-English podcast`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech NL", topic = "tech", language = "nl")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("Write the entire script in Dutch"), "Expected Dutch language instruction in prompt")
    }

    @Test
    fun `buildPrompt does not include language instruction for English podcast`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech EN", topic = "tech", language = "en")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertFalse(prompt.contains("Write the entire script in"), "Expected no language instruction for English")
    }

    @Test
    fun `buildPrompt formats date in podcast language locale`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech FR", topic = "tech", language = "fr")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        val dateLine = prompt.lines().find { it.trim().startsWith("Date:") }
        assertNotNull(dateLine, "Expected a Date line in the prompt")
        val englishDays = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        val containsEnglishDay = englishDays.any { dateLine!!.contains(it) }
        assertFalse(containsEnglishDay, "Expected French date formatting, but found English day name in: $dateLine")
    }

    @Test
    fun `buildPrompt includes language instruction for French podcast`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech FR", topic = "tech", language = "fr")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("Write the entire script in French"))
    }

    @Test
    fun `buildPrompt uses summary when available and above threshold`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech", fullBodyThreshold = 1)
        val articles = listOf(
            Article(
                id = 1, sourceId = "s1", title = "Long Article",
                body = "This is the full article body that is quite long.",
                url = "https://example.com/1", contentHash = "h1",
                summary = "This is the summary."
            )
        )
        val prompt = composer.buildPrompt(articles, podcast)
        assertTrue(prompt.contains("This is the summary."))
        assertFalse(prompt.contains("This is the full article body"))
    }

    @Test
    fun `buildPrompt uses body when summary is null`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val articles = listOf(
            Article(
                id = 1, sourceId = "s1", title = "Short Article",
                body = "Short article body content.",
                url = "https://example.com/1", contentHash = "h1",
                summary = null
            )
        )
        val prompt = composer.buildPrompt(articles, podcast)
        assertTrue(prompt.contains("Short article body content."))
    }

    @Test
    fun `compose returns CompositionResult with token usage`() = runTest {
        val composeModelDef = ResolvedModel(provider = "openrouter", model = "test-model", cost = null, stage = PipelineStage.COMPOSE)
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test Pod", topic = "tech")
        val articles = listOf(
            Article(
                id = 1, sourceId = "s1", title = "AI News", body = "body",
                url = "https://example.com/1", contentHash = "h1", summary = "AI summary."
            )
        )

        val metadata = ChatResponseMetadata.builder()
            .usage(DefaultUsage(1200, 400))
            .build()
        val chatResponse = ChatResponse(listOf(Generation(AssistantMessage("Welcome to the briefing."))), metadata)

        val callResponseSpec = mockk<ChatClient.CallResponseSpec>()
        every { callResponseSpec.chatResponse() } returns chatResponse

        val chatClientRequestSpec = mockk<ChatClient.ChatClientRequestSpec>()
        every { chatClientRequestSpec.user(any<String>()) } returns chatClientRequestSpec
        every { chatClientRequestSpec.options(any()) } returns chatClientRequestSpec
        every { chatClientRequestSpec.call() } returns callResponseSpec

        val chatClient = mockk<ChatClient>()
        every { chatClient.prompt() } returns chatClientRequestSpec
        every { chatClientFactory.createForModel(podcast.userId, composeModelDef, any(), any()) } returns chatClient

        val result = composer.compose(articles, podcast, composeModelDef)

        assertEquals("Welcome to the briefing.", result.script)
        assertEquals(1200, result.usage.inputTokens)
        assertEquals(400, result.usage.outputTokens)
    }

    @Test
    fun `an evaluation run asks for a client that bypasses the cache`() = runTest {
        val composeModelDef = ResolvedModel(provider = "openrouter", model = "test-model", cost = null, stage = PipelineStage.COMPOSE)
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test Pod", topic = "tech")
        val articles = listOf(
            Article(
                id = 1, sourceId = "s1", title = "AI News", body = "body",
                url = "https://example.com/1", contentHash = "h1", summary = "AI summary."
            )
        )
        val metadata = ChatResponseMetadata.builder().usage(DefaultUsage(10, 10)).build()
        val callResponseSpec = mockk<ChatClient.CallResponseSpec>()
        every { callResponseSpec.chatResponse() } returns
            ChatResponse(listOf(Generation(AssistantMessage("Welcome."))), metadata)
        val chatClientRequestSpec = mockk<ChatClient.ChatClientRequestSpec>()
        every { chatClientRequestSpec.user(any<String>()) } returns chatClientRequestSpec
        every { chatClientRequestSpec.options(any()) } returns chatClientRequestSpec
        every { chatClientRequestSpec.call() } returns callResponseSpec
        val chatClient = mockk<ChatClient>()
        every { chatClient.prompt() } returns chatClientRequestSpec
        every {
            chatClientFactory.createForModel(podcast.userId, composeModelDef, useCache = false, attribution = any())
        } returns chatClient

        val runConfig = mockk<RunConfig>(relaxed = true).also { every { it.bypassLlmCache } returns true }
        composer.compose(articles, podcast, composeModelDef, ComposeContext(runConfig = runConfig))

        verify {
            chatClientFactory.createForModel(podcast.userId, composeModelDef, useCache = false, attribution = any())
        }
    }

    @Test
    fun `buildPrompt includes follow-up annotation for continuation articles`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val annotations = mapOf(1L to "Previously covered Gemini 2.5 release and benchmarks")
        val prompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(followUpAnnotations = annotations))
        assertTrue(prompt.contains("[FOLLOW-UP: Previously covered Gemini 2.5 release and benchmarks]"))
    }

    @Test
    fun `buildPrompt excludes follow-up annotation when empty`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        // The prompt's own rules name the marker as a placeholder; what must be absent is a real
        // header above an article group.
        assertFalse(prompt.replace("[FOLLOW-UP: ...]", "").contains("[FOLLOW-UP:"))
    }

    @Test
    fun `buildPrompt includes grounding instruction`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("ONLY discuss topics that are present in the article summaries"))
        assertTrue(prompt.contains("Do NOT introduce facts, stories, or claims from outside the provided articles"))
    }

    @Test
    fun `buildPrompt includes sponsor message when configured`() {
        val podcast = Podcast(
            id = "p1", userId = "u1", name = "Test", topic = "tech",
            sponsor = mapOf("name" to "Acme Corp", "message" to "building the future")
        )
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("This podcast is brought to you by Acme Corp"))
        assertTrue(prompt.contains("building the future"))
        assertTrue(prompt.contains("End with a sign-off that includes a mention of the sponsor: Acme Corp"))
    }

    @Test
    fun `buildPrompt omits sponsor message when not configured`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertFalse(prompt.contains("sponsor"))
    }

    @Test
    fun `buildPrompt includes author attribution instruction`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("credit original authors when known"))
    }

    @Test
    fun `buildPrompt includes engagement techniques`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)

        assertTrue(prompt.contains("HOOK OPENING"))
        assertTrue(prompt.contains("FRONT-LOAD THE BEST STORY"))
        assertTrue(prompt.contains("SHORT SEGMENTS WITH SIGNPOSTING"))
        assertTrue(prompt.contains("EMPHASIS ON IMPORTANT NEWS"))
    }

    @Test
    fun `buildPrompt includes numbers-for-the-ear guidance`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("NUMBERS FOR THE EAR"))
        assertTrue(prompt.contains("AT MOST ONE number per sentence or claim"))
    }

    @Test
    fun `buildPrompt includes spoken model names guidance`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("MODEL, PRODUCT & PACKAGE NAMES"))
        assertTrue(prompt.contains("May Code One Flash"))
    }

    @Test
    fun `buildPrompt includes source-names-not-handles guidance`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("SOURCE NAMES, NOT HANDLES"))
    }

    @Test
    fun `buildPrompt includes research-names-for-the-ear guidance`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("RESEARCH NAMES FOR THE EAR"))
    }

    @Test
    fun `buildPrompt includes explain-for-non-experts guidance`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("EXPLAIN FOR NON-EXPERTS"))
    }

    @Test
    fun `prompt states today's and yesterday's weekday and forbids time-of-day assumptions`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(episodeDate = LocalDate.of(2026, 10, 22)))
        assertTrue(prompt.contains("DAYS AND TIMES: Today is Thursday and yesterday was Wednesday."))
        assertTrue(prompt.contains("never use a weekday as a figure of speech"))
        assertTrue(prompt.contains("never assume the time of day"))
    }

    @Test
    fun `buildPrompt puts a topic's stakes before its mechanism`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)
        assertTrue(prompt.contains("STAKES BEFORE MECHANISM: Every topic opens with what changes for the listener"))
        assertFalse(prompt.contains("ASK SO WHAT"))
    }

    @Test
    fun `buildPrompt allows TTS cues inside content`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast)

        assertTrue(prompt.contains("TTS-supported cues"))
        assertTrue(prompt.contains("ARE allowed"))
    }

    @Test
    fun `buildPrompt handles mixed summary and body articles above threshold`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech", fullBodyThreshold = 1)
        val articles = listOf(
            Article(
                id = 1, sourceId = "s1", title = "Long Article",
                body = "Long body text.",
                url = "https://example.com/1", contentHash = "h1",
                summary = "Summary of long article."
            ),
            Article(
                id = 2, sourceId = "s1", title = "Short Article",
                body = "Short body text.",
                url = "https://example.com/2", contentHash = "h2",
                summary = null
            )
        )
        val prompt = composer.buildPrompt(articles, podcast)
        assertTrue(prompt.contains("Summary of long article."))
        assertTrue(prompt.contains("Short body text."))
        assertFalse(prompt.contains("Long body text."))
    }

    @Test
    fun `buildPrompt uses full body when article count is below threshold`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val articles = listOf(
            Article(
                id = 1, sourceId = "s1", title = "Article 1",
                body = "Full body of article one.",
                url = "https://example.com/1", contentHash = "h1",
                summary = "Summary of article one."
            ),
            Article(
                id = 2, sourceId = "s1", title = "Article 2",
                body = "Full body of article two.",
                url = "https://example.com/2", contentHash = "h2",
                summary = "Summary of article two."
            )
        )
        // Default threshold is 5, 2 articles < 5 → use full body
        val prompt = composer.buildPrompt(articles, podcast)
        assertTrue(prompt.contains("Full body of article one."))
        assertTrue(prompt.contains("Full body of article two."))
        assertFalse(prompt.contains("Summary of article one."))
        assertFalse(prompt.contains("Summary of article two."))
    }

    @Test
    fun `buildPrompt uses summaries when article count is at or above threshold`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech", fullBodyThreshold = 3)
        val articles = (1..3).map { i ->
            Article(
                id = i.toLong(), sourceId = "s1", title = "Article $i",
                body = "Full body $i.",
                url = "https://example.com/$i", contentHash = "h$i",
                summary = "Summary $i."
            )
        }
        // 3 articles, threshold 3 → not below threshold → use summaries
        val prompt = composer.buildPrompt(articles, podcast)
        assertTrue(prompt.contains("Summary 1."))
        assertTrue(prompt.contains("Summary 2."))
        assertTrue(prompt.contains("Summary 3."))
        assertFalse(prompt.contains("Full body 1."))
    }

    @Test
    fun `buildPrompt includes TTS guidelines when provided`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val guidelines = "Use *word* for emphasis and [laugh] for non-verbal cues."
        val prompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(ttsScriptGuidelines = guidelines))
        assertTrue(prompt.contains("TTS script formatting:"))
        assertTrue(prompt.contains("Use *word* for emphasis"))
    }

    @Test
    fun `buildPrompt omits TTS guidelines when empty`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech")
        val prompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(ttsScriptGuidelines = ""))
        assertFalse(prompt.contains("TTS script formatting:"))
    }

    @Test
    fun `buildPrompt respects per-podcast fullBodyThreshold`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech", fullBodyThreshold = 2)
        val articles = listOf(
            Article(
                id = 1, sourceId = "s1", title = "Article 1",
                body = "Full body text.",
                url = "https://example.com/1", contentHash = "h1",
                summary = "Summary text."
            ),
            Article(
                id = 2, sourceId = "s1", title = "Article 2",
                body = "Full body text 2.",
                url = "https://example.com/2", contentHash = "h2",
                summary = "Summary text 2."
            )
        )
        // 2 articles, threshold 2 → not below → use summaries
        val prompt = composer.buildPrompt(articles, podcast)
        assertTrue(prompt.contains("Summary text."))
        assertFalse(prompt.contains("Full body text."))
    }

    @Test
    fun `prompt without subtopics has no subtopic structure block`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "T", topic = "tech")
        val articles = listOf(
            Article(id = 1, sourceId = "s1", title = "A", body = "b", url = "https://x.com/1", contentHash = "h1", summary = "s")
        )
        val prompt = composer.buildPrompt(articles, podcast)
        assertFalse(prompt.contains("Subtopic structure"))
        assertFalse(prompt.contains("subtopic:"))
        assertFalse(prompt.contains("And in brief"))
    }

    @Test
    fun `prompt with subtopics includes subtopic structure block and tags articles`() {
        val podcast = Podcast(
            id = "p1", userId = "u1", name = "T", topic = "tech",
            subtopics = com.aisummarypodcast.store.Subtopics(mapOf("LLMs" to 10, "Other AI" to 1)),
            rapidFireWeightThreshold = 3
        )
        val articles = listOf(
            Article(id = 1, sourceId = "s1", title = "A", body = "b", url = "https://x.com/1", contentHash = "h1", summary = "s1", subtopic = "LLMs"),
            Article(id = 2, sourceId = "s1", title = "B", body = "b", url = "https://x.com/2", contentHash = "h2", summary = "s2", subtopic = "Other AI")
        )
        val prompt = composer.buildPrompt(articles, podcast)
        assertTrue(prompt.contains("Subtopic structure"))
        assertTrue(prompt.contains("[subtopic: LLMs]"))
        assertTrue(prompt.contains("[subtopic: Other AI]"))
        assertTrue(prompt.contains("And in brief"))
    }

    @Test
    fun `prompt with subtopics but no full tier falls back to flat layout`() {
        val podcast = Podcast(
            id = "p1", userId = "u1", name = "T", topic = "tech",
            subtopics = com.aisummarypodcast.store.Subtopics(mapOf("LLMs" to 2)),
            rapidFireWeightThreshold = 3
        )
        val articles = listOf(
            Article(id = 1, sourceId = "s1", title = "A", body = "b", url = "https://x.com/1", contentHash = "h1", summary = "s", subtopic = "LLMs")
        )
        val prompt = composer.buildPrompt(articles, podcast)
        assertFalse(prompt.contains("Subtopic structure"))
        assertFalse(prompt.contains("And in brief"))
    }

    @Test
    fun `deep-dive prompt unchanged when subtopics disabled`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "T", topic = "tech", deepDiveEnabled = true)
        val articles = listOf(
            Article(id = 1, sourceId = "s1", title = "A", body = "b", url = "https://x.com/1", contentHash = "h1", summary = "s")
        )
        val prompt = composer.buildPrompt(articles, podcast, ComposeContext(research = sampleResearch))
        assertTrue(prompt.contains("DEEP DIVE: The \"Background research\" section below"))
        assertFalse(prompt.contains("never in rapid-fire stories"))
    }

    @Test
    fun `deep-dive prompt with subtopics restricts research to full segments`() {
        val podcast = Podcast(
            id = "p1", userId = "u1", name = "T", topic = "tech", deepDiveEnabled = true,
            subtopics = com.aisummarypodcast.store.Subtopics(mapOf("LLMs" to 10, "Other AI" to 1)),
            rapidFireWeightThreshold = 3
        )
        val articles = listOf(
            Article(id = 1, sourceId = "s1", title = "A", body = "b", url = "https://x.com/1", contentHash = "h1", summary = "s1", subtopic = "LLMs"),
            Article(id = 2, sourceId = "s1", title = "B", body = "b", url = "https://x.com/2", contentHash = "h2", summary = "s2", subtopic = "Other AI")
        )
        val prompt = composer.buildPrompt(articles, podcast, ComposeContext(research = sampleResearch))
        assertTrue(prompt.contains("ONLY in stories you cover in a full segment"))
        assertTrue(prompt.contains("never in rapid-fire stories"))
    }

    @Test
    fun `buildPrompt states the episode date, not the day the run happens`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "tech", language = "en")
        // A week back rather than a fixed date, so the day under test can never coincide with the
        // day the suite happens to run and let the assertion pass for the wrong reason.
        val episodeDate = LocalDate.now().minusWeeks(1)
        val dateFormat = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.ENGLISH)

        val prompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(episodeDate = episodeDate))

        assertTrue(
            prompt.contains("Date: ${episodeDate.format(dateFormat)}"),
            "Expected the episode's own date in the prompt"
        )
        assertFalse(
            prompt.contains(LocalDate.now().format(dateFormat)),
            "Expected today's date to be absent from a prompt for another day"
        )
    }

    @Test
    fun `buildPrompt asks for the Friday beat on the episode's Friday, not the run's`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "tech", language = "en")

        val fridayPrompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(episodeDate = LocalDate.of(2026, 9, 11)))
        val wednesdayPrompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(episodeDate = LocalDate.of(2026, 9, 9)))

        assertTrue(fridayPrompt.contains("Today is FRIDAY"))
        assertFalse(wednesdayPrompt.contains("Today is FRIDAY"))
    }

    @Test
    fun `buildPrompt picks the prompt variety of the episode date`() {
        val podcast = Podcast(id = "p1", userId = "u1", name = "Tech", topic = "tech", language = "en")
        val episodeDate = LocalDate.of(2026, 9, 9)
        val expected = PromptVarietyPicker().pick(podcast.id, episodeDate)

        val prompt = composer.buildPrompt(sampleArticles, podcast, ComposeContext(episodeDate = episodeDate))

        assertTrue(prompt.contains(PromptVarietyDescriptors.describe(expected.openingStyle)))
        assertTrue(prompt.contains(PromptVarietyDescriptors.describe(expected.signOffShape)))
    }

    @Test
    fun `focus episode prompt names the focus and spends its research on the one subject`() {
        val prompt = composer.buildPrompt(sampleArticles, Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech"), ComposeContext(focus = "Claude Opus 5.5 release", research = sampleResearch))

        assertTrue(prompt.contains("Claude Opus 5.5 release"))
        assertTrue(prompt.contains("This episode is about a single subject"))
        assertTrue(prompt.contains("Experts weigh in on o5"))
    }

    @Test
    fun `reviewer feedback is carried into the prompt`() {
        val prompt = composer.buildPrompt(sampleArticles, Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech"), ComposeContext(focus = "x", extraInstruction = "make it shorter and focus on benchmarks"))

        assertTrue(prompt.contains("make it shorter and focus on benchmarks"))
    }

    @Test
    fun `regular prompt names recent focus episodes and treats a focus match as a continuation`() {
        val prompt = composer.buildPrompt(
            sampleArticles, Podcast(id = "p1", userId = "u1", name = "Test", topic = "tech"),
            ComposeContext(
                recentFocusEpisodes = listOf(RecentFocusEpisode("Claude Opus 5.5 release", "2026-09-21T12:00:00Z")),
                research = PreComposeResearch(history = listOf(focusMatch))
            )
        )

        assertTrue(prompt.contains("\"Claude Opus 5.5 release\" (2026-09-21)"))
        assertTrue(prompt.contains("treat it as a follow-up"))
        assertTrue(prompt.contains("treat it as a continuation"))
        assertTrue(prompt.contains("[focus episode]"))
    }
}
