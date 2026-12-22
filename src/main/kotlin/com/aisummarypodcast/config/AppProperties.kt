package com.aisummarypodcast.config

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize
import java.time.Duration

@ConfigurationProperties(prefix = "app")
data class AppProperties(
    val llm: LlmProperties,
    val briefing: BriefingProperties,
    val episodes: EpisodesProperties,
    val feed: FeedProperties,
    val encryption: EncryptionProperties,
    val models: Map<String, Map<String, ModelCost>> = emptyMap(),
    val llmCache: LlmCacheProperties = LlmCacheProperties(),
    val source: SourceProperties = SourceProperties(),
    val soundcloud: SoundCloudProperties = SoundCloudProperties(),
    val x: XProperties = XProperties(),
    val episode: EpisodeProperties = EpisodeProperties(),
    val research: ResearchProperties = ResearchProperties(),
    val compose: ComposeProperties = ComposeProperties(),
    val eval: EvalProperties = EvalProperties(),
    val backup: BackupProperties = BackupProperties(),
    val previewAudio: PreviewAudioProperties = PreviewAudioProperties(),
    val publishing: PublishingProperties = PublishingProperties(),
    val experiments: ExperimentsProperties = ExperimentsProperties()
)

/**
 * [maxVariantRepeats] caps one experiment request's variants x repeats, checked before any run
 * starts. Each run is a full compose (plus recap and judge) at real cost, and the runs of one
 * experiment execute one after another.
 */
data class ExperimentsProperties(
    val maxVariantRepeats: Int = 6
)

/**
 * Publishing behaviour that is not target-specific.
 *
 * [minArticles] is the floor below which an episode is not auto-published. An episode built from
 * almost no articles is the visible symptom of an upstream fault (episode 204 went out with 1 of
 * 138 candidates after the dedup model returned empty clusters), and auto-publishing it turns a
 * recoverable internal failure into a public one. The floor applies to automatic publishing only;
 * a manual publish of the same episode still succeeds, leaving that call with the user.
 */
data class PublishingProperties(
    val minArticles: Int = 5
)

/**
 * Audio generated from a script preview. It belongs to no episode, so it lives outside the episode
 * store in [directory] and is deleted by a sweep once it is older than [retentionMinutes]. The
 * sweep runs on [sweepCron].
 */
data class PreviewAudioProperties(
    val directory: String = "./data/preview-audio",
    val retentionMinutes: Long = 120,
    val sweepCron: String = "0 */15 * * * *"
)

/**
 * Scheduled SQLite backup configuration. [directory] is a fixed filesystem path (not runtime-editable);
 * [enabled], [cron], and [retentionCount] only seed the persisted `backup_settings` row on first run —
 * the database row is the runtime source of truth and is edited from the settings page.
 */
data class BackupProperties(
    val enabled: Boolean = true,
    val cron: String = "0 0 2 * * *",
    val directory: String = "./data/backups",
    val retentionCount: Int = 7
)

data class ComposeProperties(
    val rapidFireBudgetFraction: Double = 0.15,
    val rapidFireMaxItems: Int = 6,
    // Upper bound on articles fed into a single compose request. On busy days dozens of articles can
    // survive scoring and dedup; composing all of them in one LLM call is slow (risking the compose
    // timeout) and dilutes the episode. We keep the highest-relevance articles and drop the rest.
    val maxArticles: Int = 40,
    // Upper bound on compose output tokens. Without one the provider reserves the model's entire
    // output window when checking affordability, which blocked an episode with a 402 demanding
    // credit for 131,072 tokens to write a 1,876-word script. Real compose output has ranged from
    // 2,540 to 57,546 tokens (the compose model reasons, so output far exceeds the script), so this
    // sits well above what is used and well below the model's window. A ceiling near observed usage
    // would risk truncating a script.
    val maxOutputTokens: Int = 96000,
    /**
     * Reasoning effort for composition, when the podcast does not set its own in
     * `composeSettings.reasoningEffort`. Reasoning belongs to this stage — it plans a
     * two-thousand-word script — while the structured stages ask for `none`.
     *
     * It is configurable because it is the largest cost lever in the pipeline: leaving it to the
     * routed provider produced compose output between 6,048 and 72,821 tokens for scripts of
     * comparable length, and cost between 4 and 38 cents.
     */
    val reasoningEffort: String = "medium"
)

data class ResearchProperties(
    val tavily: TavilyProperties = TavilyProperties(),
    val costBufferCents: Int = 5
)

data class TavilyProperties(
    val costPerCallCents: Int = 1
)

data class EncryptionProperties(
    val masterKey: String
)

data class LlmProperties(
    val defaults: StageDefaults = StageDefaults(),
    val maxCostCents: Int = 200,
    val scoring: ScoringProperties = ScoringProperties(),
    val dedup: DedupProperties = DedupProperties(),
    val timeouts: StageTimeouts = StageTimeouts(),
    val callLog: LlmCallLogProperties = LlmCallLogProperties()
)

/**
 * Retention for the per-request call log. The log grows with every LLM request (scoring alone
 * issues one per article), and it exists to answer how long requests take now, so it is kept for a
 * window rather than forever. Nothing depends on these rows surviving: the token and cost totals
 * an episode is billed by live on the episode.
 */
data class LlmCallLogProperties(
    val retention: Duration = Duration.ofDays(30)
)

/**
 * Request timeout per pipeline stage. One blanket value cannot serve them all: per-article scoring
 * returns in seconds and dedup in 21s to 1m44s, while composition over a large article set with
 * research and history tool calls has been observed from 1m03s up to 18m11s. A single ceiling sized
 * for compose let one hung scoring call stall a whole generation for 13 minutes; a ceiling sized for
 * scoring would fail a real compose run. Recap resolves the filter model and so takes [filter].
 *
 * Each is a hard wall-clock deadline for the whole call, not an idle timeout: `openai-java`'s
 * client-level timeout maps onto okhttp's `callTimeout`, which covers connect, write and the entire
 * response body read and is not reset by arriving bytes. Streaming a response would not extend it,
 * and Spring AI exposes no per-call override, so this is the only lever.
 */
data class StageTimeouts(
    val filter: Duration = Duration.ofMinutes(3),
    val dedup: Duration = Duration.ofMinutes(5),
    val compose: Duration = Duration.ofMinutes(10),
    /**
     * The judge reads one whole script and answers with a short list of turn indices, so it sits
     * between a single article and a dedup batch in size. It gets dedup's allowance rather than
     * compose's: nothing about locating turns justifies a twenty-minute ceiling.
     */
    val eval: Duration = Duration.ofMinutes(5)
)

data class ScoringProperties(
    val concurrency: Int = 10,
)

/**
 * Bounds the historical context sent to the topic dedup filter. Dedup only needs recent topic
 * recall to flag continuations, so we cap how many historical articles (most recent first) are
 * embedded in the prompt — keeping the request small enough for a cheap model.
 */
data class DedupProperties(
    val maxHistoricalArticles: Int = 120,
    val gate: DedupGateProperties = DedupGateProperties()
)

/**
 * The Jev already-covered gate that runs ahead of the dedup clustering call.
 *
 * Every default here was measured; see `knowledge/models-and-apis/jev-decisions-endpoint.md`.
 * [threshold] sits in the gap between the two answer distributions rather than on a slope
 * (already-covered candidates averaged 0.95, fresh ones 0.39), and errs high on purpose: a false
 * exclusion silently drops a story from the episode, where a false inclusion only leaves the
 * clustering call the work it already does.
 *
 * [summaryMaxChars] is not a crude saving. At 300 characters the gate separated the two groups
 * better than at 800 and for two thirds of the price, because the question is whether a candidate
 * is *about* an already-covered topic and a topic is legible from the opening of a summary.
 * Dropping the summary entirely missed two genuinely covered candidates.
 *
 * [maxRequestChars] bounds a request rather than a candidate count, because the endpoint rejects
 * on size: 154,644 serialised characters succeeded and 172,919 returned
 * `max_tokens_exceeded`.
 */
data class DedupGateProperties(
    val enabled: Boolean = true,
    val url: String = "https://openrouter.ai/api/alpha/decisions",
    val model: String = "liquid/d1.3-ultra",
    val threshold: Double = 0.8,
    /** A covered candidate whose new-development answer reaches this passes as a follow-up. */
    val newDevelopmentThreshold: Double = 0.5,
    val summaryMaxChars: Int = 300,
    val maxRequestChars: Int = 150_000,
    val timeout: Duration = Duration.ofSeconds(30)
)

enum class ModelType { LLM, TTS, DECISION }

/**
 * A model's pricing, and whether a podcast may still choose it.
 *
 * [selectable] exists because a model can stop being usable while its pricing must stay: an entry is
 * how a past episode's cost is resolved, so deleting one leaves those episodes with a null cost. A
 * model whose every endpoint is rejected by the `OpenRouterRouting` quantization floor — which is
 * every vendor-native model, since OpenAI, Anthropic and Google report their quantization as
 * `unknown` — answers any request with a 404, so offering it in the settings picker only invites a
 * generation that cannot succeed. Marking it unselectable keeps the price and withdraws the choice.
 */
data class ModelCost(
    val type: ModelType,
    val inputCostPerMtok: Double? = null,
    val outputCostPerMtok: Double? = null,
    val costPerMillionChars: Double? = null,
    val selectable: Boolean = true
)

data class ModelReference(
    val provider: String,
    val model: String
)

data class LlmModelOverrides(
    val stages: Map<String, ModelReference> = emptyMap()
) {
    operator fun get(key: String): ModelReference? = stages[key]
    fun isEmpty(): Boolean = stages.isEmpty()

    /** The decision model for the already-covered gate, or null to use `app.llm.dedup.gate.model`. */
    fun gateModel(): String? = stages[GATE_MODEL_KEY]?.model

    companion object {
        /** Not a [com.aisummarypodcast.llm.PipelineStage]: the gate runs inside dedup on a decision model. */
        const val GATE_MODEL_KEY = "gate"

        /** The gate calls OpenRouter's decisions endpoint, so this is the only provider it accepts. */
        const val GATE_PROVIDER = "openrouter"
    }
}

/**
 * Stage defaults for a podcast that sets no override of its own. Kept in step with
 * `app.llm.defaults` in `application.yaml`.
 *
 * Every default must be a model that clears the `OpenRouterRouting` quantization floor, which only
 * open-weight models on third-party inference endpoints do: a vendor-native endpoint (OpenAI,
 * Anthropic, Google) reports its quantization as `unknown`, which the floor rejects, so such a model
 * resolves to a request OpenRouter answers with 404 "No endpoints found". The previous filter default
 * `openai/gpt-5.4-nano` and dedup default `anthropic/claude-sonnet-4.6` were both unroutable for
 * exactly that reason.
 */
data class StageDefaults(
    val filter: ModelReference = ModelReference("openrouter", DEFAULT_STAGE_MODEL),
    val dedup: ModelReference = ModelReference("openrouter", DEFAULT_STAGE_MODEL),
    val compose: ModelReference = ModelReference("openrouter", DEFAULT_STAGE_MODEL),
    val eval: ModelReference = ModelReference("openrouter", DEFAULT_STAGE_MODEL)
)

/** The model every stage defaults to. Kept in step with `app.llm.defaults` in `application.yaml`. */
private const val DEFAULT_STAGE_MODEL = "deepseek/deepseek-v4.1-flash-1214"

data class BriefingProperties(
    val targetWords: Int = 1500,
    val fullBodyThreshold: Int = 5,
    val defaultTemperature: Double = 0.95
)

data class EpisodesProperties(
    val directory: String = "./data",
    val retentionDays: Int = 30
)

data class FeedProperties(
    val baseUrl: String = "http://localhost:8085",
    val title: String = "AI Summary Podcast",
    val description: String = "AI-generated audio briefings from your favourite content sources",
    val staticBaseUrl: String? = null,
    val ownerName: String? = null,
    val ownerEmail: String? = null,
    val author: String? = null,
    val itunesCategory: String = "Technology",
    val explicit: Boolean = false
)

data class LlmCacheProperties(
    val maxAgeDays: Int? = null
)

data class SourceProperties(
    val maxArticleAgeDays: Int = 7,
    val maxFailures: Int = 15,
    val maxBackoffHours: Int = 24,
    // If the last completed poll round is older than this (or none has completed yet), the briefing
    // generator runs a catch-up poll before composing — guards against generating on stale data
    // after the machine was asleep/offline through the scheduled time.
    val staleRoundThresholdMinutes: Int = 10,
    val pollDelaySeconds: Map<String, Int> = emptyMap(),
    val hostOverrides: Map<String, HostOverride> = emptyMap(),
    val deepFetch: DeepFetchProperties = DeepFetchProperties(),
    // Timeouts for fetching a feed. Without a read timeout a connection that died silently (the
    // machine slept mid-request) hangs the poll until the OS resets it, hours later.
    val feedConnectTimeout: Duration = Duration.ofSeconds(10),
    val feedReadTimeout: Duration = Duration.ofSeconds(30),
    // Backstop for one source's whole poll (feed, deep-fetches, storing). A poll still running after
    // this is interrupted, so it cannot hold up the rest of its poll round.
    val pollTimeout: Duration = Duration.ofMinutes(10),
    // Wait before the single retry of a fetch that failed on a dropped connection (reset, refused,
    // closed). Such failures are usually gone within seconds, and without the retry one counted
    // toward backoff and could hold up an episode waiting for the source.
    val connectionRetryDelay: Duration = Duration.ofSeconds(3),
    // Fetching hosts that resolve to loopback, private or link-local addresses is refused, so a feed
    // or page cannot make the application request its own machine or network. Tests that run a
    // local server, or a deployment with a source on its own network, set this to true.
    val allowPrivateAddresses: Boolean = false,
    // Longest article body stored, in characters. Longer bodies are truncated before storing.
    val maxBodyChars: Int = 50_000,
    // Largest feed response read. A larger one fails the poll, so an endless response cannot fill
    // the heap. Web pages have their own limit: Jsoup reads at most 2 MB.
    val maxFeedSize: DataSize = DataSize.ofMegabytes(20)
)

/**
 * Controls "deep-fetching" the full article behind an RSS link. When [enabled], the RSS fetcher
 * retrieves each entry's linked page and prefers its extracted text over the (often summary-only)
 * feed body. Hosts matching any entry in [skipHosts] are left on their feed text, since their
 * links are not scrapeable articles (e.g. Twitter/X and its mirrors, YouTube watch pages).
 */
data class DeepFetchProperties(
    val enabled: Boolean = true,
    val timeoutMs: Int = 15_000,
    val skipHosts: List<String> = listOf("x.com", "twitter.com", "nitter", "youtube.com", "youtu.be")
)

data class HostOverride(
    val pollDelaySeconds: Int = 0
)


data class SoundCloudProperties(
    val clientId: String? = null,
    val clientSecret: String? = null
)

data class XProperties(
    val clientId: String? = null,
    val clientSecret: String? = null
)

data class EpisodeProperties(
    val recapLookbackEpisodes: Int = 7,
    // Upper bound on how far an article window may reach back, however long the podcast has been
    // idle or how large a gap an earlier episode left behind.
    val maxWindowDays: Int = 7,
    // How long generation waits for every source to have polled past the window before composing
    // anyway. Covers the case where the machine was offline through part of the window: the pollers
    // need time to catch up, and an episode composed before they have is missing that content.
    val pollCoverageDeadlineMinutes: Int = 30
)
