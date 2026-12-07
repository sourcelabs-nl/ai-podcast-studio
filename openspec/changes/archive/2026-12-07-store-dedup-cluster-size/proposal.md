## Why

The dedup clustering prompt keeps at most 3 articles per cluster, so how many sources wrote about a topic is lost. Analysis of episode 355 (2026-12-07) could not measure whether trending topics (many sources) were dropped. Cluster size is the basis for a later trending signal.

## What Changes

- The dedup response gets an `articleIds` field per cluster listing ALL member candidates. The field is nullable: a response without it still parses, and labelling falls back to `selectedArticleIds`.
- Every clustered candidate has its cluster topic stored in the new column `episode_candidate_articles.topic` (migration V90).
- Gate-excluded candidates have a null topic: they never reach clustering (known gap).
- Cluster size is counted in distinct sources (`sourceId`), not articles, because several posts from one feed are one voice.
- The stage logs the 5 largest clusters by source count.
- The output token budget per candidate rises from 90 to 100, for the ids now listed in `articleIds`.
- No ranking or composer change: storage and measurement only.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `article-dedup-filter`: cluster output gains `articleIds`, the token budget per candidate becomes 100, and cluster topics are stored and measured.

## Impact

- Code: `TopicDedupFilter`, `LlmPipeline`, `EpisodeService`, `EpisodeCandidateArticle`, `EpisodeCandidateArticleRepository`, migration `V90__add_topic_to_episode_candidate_articles.sql`, and their tests.
- Database: one nullable column added to `episode_candidate_articles`.
- No API or dependency changes.
