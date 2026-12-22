package com.aisummarypodcast.architecture

import com.aisummarypodcast.llm.ChatClientFactory
import com.aisummarypodcast.llm.JevClient
import com.aisummarypodcast.llm.OpenRouterGenerationClient
import com.aisummarypodcast.research.ResearchService
import com.aisummarypodcast.research.TavilyClient
import com.aisummarypodcast.source.PageFetcher
import com.aisummarypodcast.source.RssFeedFetcher
import com.aisummarypodcast.source.UrlGuard
import com.aisummarypodcast.tts.ElevenLabsApiClient
import com.aisummarypodcast.tts.InworldApiClient
import com.aisummarypodcast.user.LlmProviderTestService
import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.jsoup.Jsoup
import org.junit.jupiter.api.Test
import org.springframework.ai.chat.client.ChatClient
import org.springframework.ai.openai.OpenAiChatModel
import org.springframework.web.client.RestClient
import java.net.URL
import java.net.http.HttpClient
import kotlin.reflect.KClass

/** Keeps the security guards from being bypassed by new code. Extend a list only after a review. */
class SecurityArchitectureTest {

    private val production = ClassFileImporter()
        .withImportOption(ImportOption.DoNotIncludeTests())
        .importPackages("com.aisummarypodcast")

    /** Fetch URLs a third party controls, so each has to use [UrlGuard]. */
    private val guardedFetchers = listOf(PageFetcher::class, RssFeedFetcher::class)

    /** Call one configured provider host; no outside content decides the URL. */
    private val providerClients = listOf(
        JevClient::class, OpenRouterGenerationClient::class, ResearchService::class, TavilyClient::class,
        ElevenLabsApiClient::class, InworldApiClient::class, LlmProviderTestService::class
    )

    @Test
    fun `only reviewed classes make HTTP requests`() {
        noClasses().that(areNot(guardedFetchers + providerClients))
            .should().dependOnClassesThat().belongToAnyOf(RestClient::class.java, HttpClient::class.java)
            .check(production)
    }

    @Test
    fun `only the page fetcher connects through Jsoup, and nothing opens a raw URL`() {
        noClasses().that(areNot(listOf(PageFetcher::class))).should().callMethod(Jsoup::class.java, "connect", String::class.java).check(production)
        noClasses().should().callMethod(URL::class.java, "openStream")
            .orShould().callMethod(URL::class.java, "openConnection").check(production)
    }

    @Test
    fun `every fetcher of outside URLs uses the URL guard`() {
        for (fetcher in guardedFetchers) {
            classes().that().haveFullyQualifiedName(fetcher.java.name)
                .should().dependOnClassesThat().haveFullyQualifiedName(UrlGuard::class.java.name).check(production)
        }
    }

    @Test
    fun `only the chat client factory builds a model, so every request carries the system message`() {
        noClasses().that(areNot(listOf(ChatClientFactory::class)))
            .should().dependOnClassesThat().belongToAnyOf(OpenAiChatModel::class.java)
            .orShould().callMethod(ChatClient::class.java, "builder", org.springframework.ai.chat.model.ChatModel::class.java)
            .orShould().callMethod(ChatClient::class.java, "create", org.springframework.ai.chat.model.ChatModel::class.java)
            .check(production)
    }

    /** Neither [allowed] nor a lambda or companion compiled into its own class inside one of them. */
    private fun areNot(allowed: List<KClass<*>>): DescribedPredicate<JavaClass> {
        val names = allowed.map { it.java.name }
        return DescribedPredicate.describe("are not ${allowed.map { it.simpleName }}") { candidate ->
            names.none { candidate.name == it || candidate.name.startsWith("$it$") }
        }
    }
}
