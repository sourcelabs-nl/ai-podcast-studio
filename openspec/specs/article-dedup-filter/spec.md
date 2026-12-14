# Capability: Article Dedup Filter

## Purpose

Topic-based deduplication filter that clusters candidate articles by topic, compares them against historical episode articles, and returns a filtered, annotated set for composition.

## Requirements

### Requirement: Topic dedup filter clusters and deduplicates articles before composition
The system SHALL provide a `TopicDedupFilter` component that clusters candidate articles by topic, compares them against historical episode articles, and returns a filtered, annotated set for composition. The filter SHALL use the filter model (cheap LLM) via a single call.

The filter SHALL receive:
- Candidate articles: list of articles with `id`, `title`, and `summary`
- Historical articles: list of articles from recent GENERATED episodes, with `episodeId`, `articleId`, `title`, and `summary`

The filter SHALL output a structured result with a `clusters` array. Each cluster SHALL contain:
- `topic`: short label describing the topic
- `status`: `NEW` (not covered in any recent episode) or `CONTINUATION` (covered before, with or without new developments)
- `previousContext`: (CONTINUATION only) one sentence describing what was covered before
- `articleIds`: all candidate article IDs in this cluster, selected or not (the cluster's real size). The field is optional: a response that omits it SHALL still parse, and the cluster's `selectedArticleIds` then identify its members
- `selectedArticleIds`: article IDs to keep for composition (empty means skip the topic entirely)

#### Scenario: New topic with single article passes through
- **WHEN** a candidate article about "NVIDIA Blackwell GPU pricing" has no matching topic in historical articles
- **THEN** the filter creates a NEW cluster with that article in `selectedArticleIds`

#### Scenario: New topic with multiple articles selects top 3
- **WHEN** 5 candidate articles all cover "GPT-5 benchmark leaks" and no historical article covers this topic
- **THEN** the filter creates a NEW cluster with the 3 most comprehensive/complementary articles in `selectedArticleIds`

#### Scenario: New topic with 3 or fewer articles keeps all
- **WHEN** 2 candidate articles cover "Rust async runtime changes" with no historical match
- **THEN** the filter creates a NEW cluster with both articles in `selectedArticleIds`

#### Scenario: Continuation topic with new development keeps articles
- **WHEN** candidate articles cover "Gemini 2.5 pricing" and historical articles from a recent episode covered "Gemini 2.5 release and benchmarks"
- **THEN** the filter creates a CONTINUATION cluster with `previousContext` describing the prior coverage, and `selectedArticleIds` containing up to 3 articles with the new pricing information

#### Scenario: Continuation topic with no new development skips all
- **WHEN** candidate articles cover "Claude Code 1M context" and historical articles already covered the same announcement with the same facts
- **THEN** the filter creates a CONTINUATION cluster with `selectedArticleIds` empty

#### Scenario: Cross-source duplicates within today's batch merged into one cluster
- **WHEN** TechCrunch and The Verge both publish articles about the same Google announcement today
- **THEN** both articles appear in the same cluster, and the filter selects up to 3 with complementary coverage

#### Scenario: High-scoring single-source article not over-clustered
- **WHEN** a unique research paper about "formal verification of LLM agents" has no close match in other candidates or historical articles
- **THEN** the filter creates a single-article NEW cluster rather than merging it with loosely related topics

#### Scenario: Cluster lists all its members
- **WHEN** 5 candidate articles cover one topic and 3 are selected
- **THEN** the cluster's `articleIds` names all 5 and its `selectedArticleIds` names the 3

#### Scenario: Response without articleIds still parses
- **WHEN** the dedup response carries clusters with no `articleIds` field
- **THEN** the response parses and each cluster's selection still decides what is composed

### Requirement: Dedup filter transforms output into annotated article blocks for composer
The system SHALL transform the dedup filter's cluster output into the composer's article input format. For CONTINUATION clusters with selected articles, the system SHALL prepend a `[FOLLOW-UP: ...]` header above the article group in the composer prompt, containing the `previousContext` from the cluster. For NEW clusters, articles SHALL appear without any header annotation.

#### Scenario: Continuation articles annotated with follow-up header
- **WHEN** a CONTINUATION cluster has `previousContext` = "Gemini 2.5 was released with benchmarks in a recent episode" and selected articles about pricing
- **THEN** the composer prompt includes `[FOLLOW-UP: Gemini 2.5 was released with benchmarks in a recent episode -- today's articles cover new pricing details]` above those articles

#### Scenario: New topic articles have no annotation
- **WHEN** a NEW cluster has 2 selected articles about a brand-new topic
- **THEN** the articles appear in the composer prompt without any `[FOLLOW-UP: ...]` header

### Requirement: Dedup filter fetches historical articles from recent episodes
The system SHALL fetch historical articles by joining `episode_articles` with `articles` for the most recent N GENERATED episodes (where N is the podcast's `recapLookbackEpisodes` or the global default). Only episodes with status `GENERATED` SHALL be included. The deduplicated historical set SHALL then be capped to the most-recent `app.llm.dedup.max-historical-articles` articles (default 120) before being passed to the filter. The historical block embedded in the dedup prompt SHALL include article **titles only** (summaries SHALL NOT be embedded), since titles are sufficient for topic recall and full summaries needlessly bloat the prompt. Each historical title SHALL be truncated to a fixed maximum length so that an oversized source title (e.g. a Twitter/Nitter post embedded as a title) cannot dominate the prompt.

#### Scenario: Historical articles fetched from last 7 generated episodes
- **WHEN** the dedup filter runs for a podcast with default lookback (7) and there are 10 GENERATED episodes
- **THEN** historical articles are fetched from the 7 most recent GENERATED episodes only

#### Scenario: Discarded and pending episodes excluded from history
- **WHEN** the most recent 3 episodes are DISCARDED and the 4th is GENERATED
- **THEN** historical articles are only fetched from GENERATED episodes, skipping the discarded ones

#### Scenario: Historical articles capped to the configured maximum
- **WHEN** the lookback episodes contain 300 distinct historical articles and `max-historical-articles` is 120
- **THEN** only the 120 most-recent historical articles are passed to the filter

#### Scenario: Historical block contains titles without summaries
- **WHEN** a historical article has a title "GLM-5.2 launches" and a non-empty summary
- **THEN** the dedup prompt's historical block contains the title but NOT the summary text

#### Scenario: Oversized historical title is truncated
- **WHEN** a historical article's title is a 500-character Twitter post embedded as the title
- **THEN** the dedup prompt's historical block contains a truncated form of the title (with an ellipsis), not the full 500 characters

### Requirement: Dedup filter salvages a truncated response, and otherwise fails the episode
The dedup stage SHALL state an explicit reasoning effort of `none` rather than omitting the reasoning block, and SHALL NOT rely on the model it runs on to be non-reasoning.

The dedup model reasons by default: OpenRouter reports `~deepseek/deepseek-v4-flash-latest` as `default_enabled: true` at `default_effort: "high"`, and an absent reasoning parameter is inferred from that default. Because reasoning tokens are charged against the same output-token cap as the JSON, omitting the block consumed the whole budget and returned empty content, failing episode 200 on five successive attempts. Measured on the live API for that model, an omitted block cost 47 reasoning tokens on a one-line task where an explicit `effort: "none"` cost none; a bounded `effort: "low"` cost 22 on the same task but still consumed a full 23,940-token dedup budget on a real prompt, so bounding the effort is not sufficient and only `none` is.

`TopicDedupFilter` SHALL parse from the first brace or bracket in the response rather than from the start of the text, so that a prose lead-in or a markdown code fence is ignored. Episode 202's response was complete, valid JSON and still cost the episode, because it arrived as `**Output:**` followed by a ```json fence. The strict parse SHALL read a single JSON value and stop, so a closing fence or any trailing chatter is ignored without the end of the payload having to be located: a stray bracket in a sign-off must not be mistaken for it. The salvage SHALL read to the end of the response, because a truncated response's last closer sits inside the element it was cut off in and stopping there would discard the complete elements before it.

`TopicDedupFilter` SHALL accept either shape the model answers with: the `{ "clusters": [...] }` object the prompt asks for, or a bare cluster array. Both the strict parse and the salvage SHALL handle both shapes.

`TopicDedupFilter` SHALL parse the response strictly first. When the strict parse fails because the response is truncated, the filter SHALL recover the complete cluster objects from the incomplete cluster array instead of discarding the response. A truncated dedup response is safe to act on because an article that no surviving cluster mentions is simply not selected for composition, which is the conservative outcome.

A salvaged response SHALL be accepted only when it still selects at least `app.compose.max-articles` articles. At or above that count the truncated tail provably could not have changed what gets composed, because the compose cap would have discarded the surplus anyway. A salvage SHALL be logged at WARN with the recovered cluster count and the selected article count.

`TopicDedupFilter` SHALL retry the dedup LLM call (at least once) when neither a strict parse nor an acceptable salvage is available. Every attempt SHALL send a prompt distinct from every other attempt of the same call: the first attempt SHALL send the prompt unchanged, and each subsequent attempt SHALL append a correction that names the attempt number, states that the previous response could not be parsed, and asks for the raw `{ "clusters": [ ... ] }` object with no reasoning, commentary, or markdown code fences.

Sending the byte-identical prompt on a retry cannot succeed. The `llm-cache` capability keys entries on prompt text and rejects only blank completions, so a model that wraps its JSON in prose has that unparseable answer cached: every retry replays it from cache in milliseconds and the exponential backoff accomplishes nothing. Episode 202 burned three attempts at four milliseconds each without reaching the model, and a manual retry half an hour later did the same, so the episode could not be recovered by retrying at all.

If no attempt yields either a strict parse or an acceptable salvage, the error SHALL propagate: the system SHALL NOT silently fall back to composing un-deduped articles. During episode generation a propagated dedup failure SHALL fail the episode (status `FAILED`, retryable). During preview a propagated dedup failure SHALL be surfaced as an error to the caller. The error SHALL describe the response as unparseable rather than as truncated, because an off-schema response reaches the same branch.

#### Scenario: Dedup requests no reasoning
- **WHEN** the dedup request is built for an `openrouter` model
- **THEN** the extra body's `reasoning` object carries `effort` `none` and `exclude`, rather than the block being omitted

#### Scenario: Response wrapped in prose and a code fence is parsed
- **WHEN** the dedup response is complete JSON preceded by a `**Output:**` lead-in and wrapped in a ```json fence
- **THEN** the clusters are parsed and the episode is composed from them

#### Scenario: Chatter after the JSON is ignored
- **WHEN** the dedup response is followed by a sign-off containing a stray bracket
- **THEN** the clusters are parsed and the sign-off is ignored

#### Scenario: Bare cluster array is parsed
- **WHEN** the dedup response is a bare array of cluster objects rather than the asked-for `{ "clusters": [...] }` object
- **THEN** the array is read as the cluster list

#### Scenario: Truncated bare array is salvaged
- **WHEN** a bare cluster array is cut off part-way through a later element
- **THEN** the complete elements before the cut are recovered

#### Scenario: Truncated response with enough clusters is salvaged
- **WHEN** the dedup response is cut off mid-array after 234 complete clusters that together select at least `app.compose.max-articles` articles
- **THEN** the 234 clusters are used, a WARN records the salvage, and the episode is composed from them

#### Scenario: Truncated response with too few clusters is retried
- **WHEN** the dedup response is cut off after 3 complete clusters selecting 5 articles and `app.compose.max-articles` is 40
- **THEN** the attempt fails and the retry applies rather than composing from 5 articles

#### Scenario: Articles beyond the truncation point are not composed
- **WHEN** a salvaged response's surviving clusters mention only some of the candidate articles
- **THEN** the unmentioned candidates are not selected for composition

#### Scenario: First attempt sends the prompt unchanged
- **WHEN** the dedup call's first attempt is made
- **THEN** the prompt carries no correction text

#### Scenario: Retry appends a JSON-only correction
- **WHEN** the dedup call's first attempt fails and a second is made
- **THEN** the second prompt is the original prompt followed by a correction naming attempt 2 and asking for the raw clusters object only

#### Scenario: Every attempt sends a distinct prompt
- **WHEN** the dedup call fails on all attempts
- **THEN** the prompts sent are all different from one another, so no attempt can be served a cached response from an earlier attempt

#### Scenario: Dedup failure fails the episode
- **WHEN** the dedup LLM call yields neither a strict parse nor an acceptable salvage on every retry during episode generation
- **THEN** the episode is marked FAILED and is NOT composed with un-deduped articles

#### Scenario: Dedup failure surfaces during preview
- **WHEN** the dedup LLM call fails on every retry during a preview
- **THEN** the preview reports an error rather than returning an un-deduped script

#### Scenario: Empty filtered result still skips the episode (not an error)
- **WHEN** dedup succeeds but every cluster selects no articles (all continuations with no new developments)
- **THEN** the pipeline skips briefing generation for that run without raising an error

### Requirement: Dedup filter bounds its output with a candidate-scaled token budget
`TopicDedupFilter` SHALL cap the dedup call's output tokens with a budget derived from the number of candidate articles, rather than a fixed value. The budget SHALL be `100 * candidateCount`, clamped to a floor of 8000 and a ceiling of 32000 tokens.

The budget SHALL scale with the candidate count because the prompt requires every candidate article to appear in exactly one cluster, so a legitimate response's length is proportional to its input: observed runs returned 29 clusters for 37 candidates, 39 for 39, 50 for 56 and 44 for 68. At roughly 100 output tokens per candidate (topic label, status, a CONTINUATION's `previousContext` sentence, the selected ids and the candidate's own id in `articleIds`), a 183-candidate day needs some 18,000 tokens. A fixed 8000-token cap truncated episode 191's response mid-array at cluster 234 and cost the episode.

The ceiling SHALL be retained so that a degenerating response (for example a repetition loop emitting near-duplicate clusters indefinitely) is still cut off in seconds rather than streaming for minutes. The ceiling SHALL stay well inside the dedup model's context window.

#### Scenario: Budget scales with a large candidate set
- **WHEN** dedup runs with 183 candidate articles
- **THEN** the request's output-token cap is 18300, not 8000

#### Scenario: Small candidate set gets the floor
- **WHEN** dedup runs with 12 candidate articles
- **THEN** the request's output-token cap is the 8000-token floor, not 1200

#### Scenario: Very large candidate set is bounded by the ceiling
- **WHEN** dedup runs with 900 candidate articles
- **THEN** the request's output-token cap is the 32000-token ceiling, not 90000

### Requirement: Follow-up annotations are persisted with the episode's article links
The follow-up context the dedup filter produces for a CONTINUATION cluster SHALL be persisted on the episode-article link, as `episode_articles.follow_up_context`, alongside the `topic` and `topic_order` already stored there. It SHALL be persisted on every path that writes a link, so that both a scheduled generation and a regeneration store it.

The column SHALL be nullable: a NEW cluster's articles carry no context, and links written before the column existed read back as no annotation.

#### Scenario: A continuation's context is persisted
- **WHEN** dedup returns a CONTINUATION cluster whose `previousContext` is "Gemini 2.5 was released with benchmarks in a recent episode"
- **THEN** each selected article's episode-article link stores that context

#### Scenario: A new topic stores no context
- **WHEN** dedup returns a NEW cluster
- **THEN** its articles' links store a null follow-up context

#### Scenario: A pre-existing link reads back as unannotated
- **WHEN** an episode's links were written before the column existed
- **THEN** they read back with no follow-up context rather than failing

### Requirement: The dedup annotations outrank the history-lookup tool
The compose prompt SHALL treat the `[FOLLOW-UP: ...]` headers as authoritative for what is new and what is a continuation. The `searchPastEpisodes` tool SHALL remain available for referencing prior coverage accurately and for avoiding repeated phrasing, but a keyword match alone SHALL NOT be grounds to skip a story or demote it out of the lead, and the prompt SHALL state that an article carrying no `[FOLLOW-UP: ...]` header is to be treated as new.

Dedup compares candidate titles and summaries against the actual set of historical episode articles. The tool matches keywords against past scripts, so a product name recurring in a different story reads as a hit. Instructed to treat any hit as prior coverage, the composer claimed the GPT-6 Astra launch had been "covered yesterday" on three keyword matches, when the previous episode never mentioned it and the older match was a pre-release benchmark story, and it demoted the day's lead story accordingly.

#### Scenario: A keyword hit does not demote an unannotated story
- **WHEN** `searchPastEpisodes` returns matches for a story that carries no `[FOLLOW-UP: ...]` header
- **THEN** the prompt requires the story still be treated as new and to remain eligible for the lead

#### Scenario: Prior coverage may be asserted from an annotation
- **WHEN** an article group carries a `[FOLLOW-UP: ...]` header
- **THEN** the script may reference that prior coverage

#### Scenario: The rule reaches every composer
- **WHEN** a briefing, dialogue or interview prompt is built
- **THEN** it contains the annotation-primacy rule

### Requirement: Dedup logs an abnormal finish reason
`TopicDedupFilter` SHALL log the dedup response's finish reason at WARN whenever it is anything other than a normal stop, together with the output-token budget the request carried. When the finish reason is a normal stop, or when the provider reports no finish reason at all, no such log SHALL be emitted.

Budget exhaustion and a transport fault were previously indistinguishable in the logs. A response the model cut off at the cap raises `OpenAIInvalidDataException("Error reading response")` from the client, the same message a read timeout produces, so episode 200's five failed attempts gave no indication that the budget was the cause. The finish reason is the field that separates them: the first run after this was added reported `LENGTH against an output budget of 23940 tokens`, which identified the cause immediately.

#### Scenario: A truncated response names the budget
- **WHEN** the dedup response's finish reason is `LENGTH` for a request whose output-token budget was 23940
- **THEN** a WARN records the finish reason and that budget

#### Scenario: A normal completion logs no warning
- **WHEN** the dedup response's finish reason is a normal stop
- **THEN** no finish-reason warning is logged

#### Scenario: A missing finish reason logs no warning
- **WHEN** the provider reports no finish reason
- **THEN** no finish-reason warning is logged, because a provider that reports nothing says nothing about the budget

### Requirement: An already-covered gate runs ahead of the dedup clustering call

`TopicDedupFilter` SHALL ask a Jev already-covered gate, before it builds its clustering prompt, which of the candidate articles merely repeat a topic the recent episodes already covered, and SHALL exclude those candidates from the prompt.

The gate SHALL ask two `noul` questions per candidate. The first states that the candidate is about a topic already in `covered_topics`, including a repeat from another source, under another headline, or as a fresh analysis, benchmark or follow-up. The second states that the candidate reports a development no covered topic already describes: a different model, version or release than the one covered, a launch of something covered only as a teaser or announcement, or new results or numbers about a covered thing. A candidate SHALL be excluded only when its first answer is at or above the configured threshold, default 0.8, AND its second answer is below the configured new-development threshold, default 0.5 (`app.llm.dedup.gate.new-development-threshold`). A missing second answer SHALL count as 0.0, so the gate never excludes less than the first question alone implies. A follow-up reporting a new development SHALL therefore reach the clustering call, which decides `CONTINUATION` with `previousContext`. Excluding every follow-up gated 20 of 51 candidates in episode 355, all about its most-discussed topics, and left a dry episode of single-source items. The exception SHALL be a question of its own: one proposition stating both sides let straight repeats through at 0.65 and 0.75.

Both questions SHALL be asked against a single shared state carrying the candidate titles and summaries alongside the covered topics, in one request. It SHALL NOT issue one request per candidate: each request would re-send the covered-topics record, which measured at $0.00605 for 60 candidates against $0.00074 for the same 60 batched, and against $0.00354 for the clustering call the gate exists to relieve.

Measured over 60 candidates, of which 20 were drawn from the previous episode and so provably already covered, that threshold excluded all 20 and flagged the same 4 of the 40 remaining candidates that the clustering call independently treated as covered. Separation between the two groups was AUC 0.99.

The gate changes what the clustering call is asked to cluster; it does not change what that call decides about what it still sees. Clustering, per-cluster selection and `previousContext` remain the clustering call's work, none of them being a closed decision Jev can answer.

#### Scenario: An already-covered candidate never reaches the clustering prompt
- **WHEN** a candidate's already-covered answer is 0.95, its new-development answer is 0.2 and the threshold is 0.8
- **THEN** it is absent from the candidate block of the dedup prompt and is not selected for composition

#### Scenario: A fresh candidate is passed through
- **WHEN** a candidate's already-covered answer is 0.2
- **THEN** it appears in the dedup prompt exactly as it does today

#### Scenario: A candidate exactly at the threshold is excluded
- **WHEN** a candidate's already-covered answer equals the threshold and its new-development answer is below its threshold
- **THEN** it is excluded, the threshold being inclusive

#### Scenario: The gate is skipped when nothing has been covered
- **WHEN** the history carries no covered topics
- **THEN** no gate request is made and every candidate reaches the clustering prompt

#### Scenario: A follow-up with a new development passes the gate
- **WHEN** a candidate's already-covered answer is 0.9 and its new-development answer is 0.73
- **THEN** it is not excluded and reaches the clustering prompt

#### Scenario: A repeat of covered news is excluded
- **WHEN** a candidate's already-covered answer is 0.9 and its new-development answer is 0.23
- **THEN** it is excluded

#### Scenario: A missing new-development answer counts as nothing new
- **WHEN** a candidate's already-covered answer is 0.9 and the response carries no new-development answer
- **THEN** it is excluded

#### Scenario: Both questions share one request
- **WHEN** the gate runs for a set of candidates
- **THEN** each request carries both questions for every candidate in its chunk

### Requirement: An unavailable gate leaves the stage exactly as it was

When the gate returns no answers, for any reason, `TopicDedupFilter` SHALL cluster the full candidate list and SHALL NOT fail, skip the stage, or drop any candidate. A candidate for which the gate returned no answer SHALL be treated as not covered.

The gate is an optimisation over a stage that already works. The decisions endpoint is alpha and served by one provider with no fallback, so an outage there must cost the pipeline nothing beyond the gate's own latency. Failing an episode on it would trade a documented weakness for a new one.

#### Scenario: A gate outage does not fail the episode
- **WHEN** the gate is unreachable during episode generation
- **THEN** the dedup stage clusters every candidate and the episode proceeds

#### Scenario: A partial answer set drops only what it answered for
- **WHEN** the gate answers for some candidates and not others
- **THEN** only the answered candidates at or above the threshold are excluded, and the unanswered ones are clustered

#### Scenario: A gate outage is visible
- **WHEN** the gate returns no answers
- **THEN** a warning records that the stage ran ungated

### Requirement: The gate may not end a run on its own

When the gate excludes every candidate, `TopicDedupFilter` SHALL cluster the full candidate list instead, log a warning, and let the clustering call decide. The gate SHALL NOT be able to produce an empty filter result by itself.

An empty filter result ends the run: the pipeline reads it as "every topic was already covered" and skips the episode without raising an error, which on a genuinely quiet day is correct. A gate malfunction excluding everything would be indistinguishable from that quiet day and would silently cost an episode, the same shape of failure as episode 204 composing from a single article. Deciding that nothing is left to say belongs to the clustering call, whose response is checked for degeneracy before it is acted on.

#### Scenario: A gate excluding everything is overruled
- **WHEN** the gate returns an answer at or above the threshold for every candidate
- **THEN** every candidate reaches the clustering prompt and a warning records that the gate was overruled

#### Scenario: The clustering call may still end the run
- **WHEN** the gate is overruled and the clustering call then selects no article from any cluster
- **THEN** the filter result is empty and the run is skipped, on the clustering call's evidence

### Requirement: The gate's cost and effect are accounted on the dedup stage

The gate's provider-reported cost SHALL be added to the dedup stage's reported cost, and the number of candidates it excluded SHALL be logged with the candidate count before and after.

A Jev call passes through neither `CachingChatModel` nor `CostEstimator`, so without this it would be spend the cost reporting cannot see. The exclusion count is what makes the gate's effect auditable against the clustering call that follows it: a gate that starts excluding most of the candidate set is a fault, and nothing else in the stage would reveal it.

#### Scenario: Gate cost reaches the stage total
- **WHEN** the gate reports a cost and the clustering call reports a cost
- **THEN** the dedup stage's reported cost is their sum

#### Scenario: The exclusion is logged
- **WHEN** the gate excludes 25 of 60 candidates
- **THEN** a log line records both counts

#### Scenario: An ungated run adds no cost
- **WHEN** the gate returned no answers
- **THEN** the dedup stage's reported cost is the clustering call's alone

### Requirement: Each article appears at most once in the filtered result

The dedup filter SHALL return each article at most once, regardless of how many clusters the LLM listed it in. When an article id appears in the `selectedArticleIds` of more than one cluster, the system SHALL keep the occurrence from the first such cluster in the model's own ordering (so the article's follow-up context and topic label come from the cluster the model considered most relevant) and discard the rest.

The system SHALL log a warning when any article was selected by more than one cluster, since a response that multiplies its input signals a degenerating dedup call.

The compose-input cap SHALL additionally de-duplicate by article id before ranking and truncating, so that the composer cannot receive the same article twice even if an upstream component returns duplicates.

#### Scenario: Article selected by two clusters appears once
- **WHEN** the dedup LLM returns article 42 in both a NEW cluster "agent benchmarks" and a CONTINUATION cluster "coding agents"
- **THEN** the filtered result contains article 42 exactly once, annotated with the NEW cluster's topic, since that cluster came first in the response

#### Scenario: Duplicate selection is warned about
- **WHEN** a dedup response selects at least one article in more than one cluster
- **THEN** a warning is logged reporting how many duplicate selections were discarded

#### Scenario: Filtered result never exceeds the candidate count
- **WHEN** 68 candidates are filtered and the LLM emits 44 clusters collectively naming 356 article ids
- **THEN** the filtered result contains at most 68 articles

#### Scenario: Compose cap counts distinct articles
- **WHEN** the compose cap is 40 and the filtered result contains 9 distinct articles repeated to a length of 356
- **THEN** the composer receives 9 articles, not 40 slots filled with repeats

#### Scenario: Dedup log reports distinct counts
- **WHEN** the dedup filter completes
- **THEN** the logged "selected" count is the number of distinct articles returned

#### Scenario: Normal response is unaffected
- **WHEN** a dedup response selects each article in exactly one cluster
- **THEN** the filtered result is identical to what it would have been before this requirement, in the same order

### Requirement: Dedup recalls topics, not only headlines

The dedup prompt SHALL carry the cluster topic labels of recent episodes alongside the historical
article titles, and SHALL treat that list as the authoritative record of what the podcast has
already said.

Titles alone are not sufficient recall. A topic enters an episode through whichever article happened
to be selected for it, and that article's headline may be about something else entirely: episode
221 covered a DeepSeek release under the label `DeepSeek v4.1 Flash vs GLM 5.3 Flash comparison`,
carried by a post headlined about the GLM comparison with "DeepSeek" nowhere in its title. Given
titles only there was nothing for the next day's dedup to match on, and the release was composed a
second time as fresh news.

A cluster matching a covered topic SHALL be `CONTINUATION` even when its articles are new, from a
different source, or differently headlined. A fresh analysis, technical report, benchmark or
follow-up concerning an already-covered release SHALL be a `CONTINUATION` rather than a `NEW`
release, and its `previousContext` SHALL say what was covered before.

When there are no covered topics the block SHALL be omitted, as the historical-articles block
already is.

#### Scenario: A new article on an already-covered topic is a continuation

- **WHEN** a candidate article analyses a model release that a recent episode already covered, under
  a different headline and from a different source
- **THEN** its cluster is `CONTINUATION` with a `previousContext` describing the earlier coverage,
  not a `NEW` release

#### Scenario: No covered topics yet

- **WHEN** no recent episode carries a topic label
- **THEN** the prompt omits the covered-topics section entirely

### Requirement: Dedup stores each candidate's cluster topic and measures cluster size
`TopicDedupFilter` SHALL return the cluster topic of every candidate the clustering call placed, keyed by article id, covering the unselected members as well as the selected ones. A candidate named only in a cluster's `selectedArticleIds` SHALL take that cluster's topic. An id that is not a candidate SHALL be ignored, and a candidate named by two clusters SHALL keep the first topic.

The pipeline SHALL persist that topic on the candidate's `episode_candidate_articles` row, in the nullable column `topic`. A candidate the already-covered gate excluded never reaches clustering and SHALL have a null `topic`.

The stage SHALL measure a cluster's size in distinct sources (`sourceId`), not in articles, because several posts from one feed are one voice. It SHALL log the 5 largest clusters by source count, with the article count as the tie-break. This change stores and measures only: it SHALL NOT alter ranking, selection or composition.

#### Scenario: Unselected cluster members keep the topic
- **WHEN** a cluster lists 5 candidates in `articleIds` and selects 3
- **THEN** all 5 candidates are stored with the cluster's topic

#### Scenario: Gate-excluded candidate has no topic
- **WHEN** the already-covered gate excludes a candidate before clustering
- **THEN** its `episode_candidate_articles.topic` is null

#### Scenario: Selected id missing from articleIds still gets the topic
- **WHEN** a cluster names a candidate only in `selectedArticleIds`
- **THEN** that candidate is stored with the cluster's topic

#### Scenario: Unknown id is ignored
- **WHEN** a cluster names an id that is not among the candidates
- **THEN** no topic is stored for it

#### Scenario: Cluster size counts distinct sources
- **WHEN** a topic holds 4 articles from 2 sources
- **THEN** its size is 2 sources and 4 articles

#### Scenario: Largest clusters are logged
- **WHEN** the stage finishes with more than 5 clusters
- **THEN** the log names the 5 with the most sources, each with its source and article counts

### Requirement: The gate runs on the podcast's chosen decision model

The already-covered gate SHALL call the decision model stored under the `gate` key of the podcast's `llmModels` overrides, and SHALL fall back to `app.llm.dedup.gate.model` (default `liquid/d1.3-ultra`) when the podcast sets none. Saving a podcast whose gate model is not a configured, selectable model of type `decision` SHALL fail with 400. The episode costs view SHALL name the model the episode's own `dedup-gate` requests used.

#### Scenario: A podcast override is used
- **WHEN** a podcast's `llmModels.gate` is `openrouter` / `baseten/mammoth-1`
- **THEN** the gate's requests name `baseten/mammoth-1`

#### Scenario: No override falls back to the configured model
- **WHEN** a podcast has no `gate` entry
- **THEN** the gate's requests name `app.llm.dedup.gate.model`

#### Scenario: A chat model is rejected as gate model
- **WHEN** a podcast is saved with `llmModels.gate` naming a model of type `llm`
- **THEN** the request fails with 400 and nothing is saved

#### Scenario: The costs view names the model that ran
- **WHEN** an episode's `dedup-gate` requests ran on `liquid/d1.3-ultra`
- **THEN** its costs view names `liquid/d1.3-ultra`, whatever the configured default is now
