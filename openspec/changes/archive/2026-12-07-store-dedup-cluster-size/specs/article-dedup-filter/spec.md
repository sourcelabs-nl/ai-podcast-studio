# Spec Delta

## MODIFIED Requirements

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

## ADDED Requirements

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
