# Spec Delta

## MODIFIED Requirements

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
