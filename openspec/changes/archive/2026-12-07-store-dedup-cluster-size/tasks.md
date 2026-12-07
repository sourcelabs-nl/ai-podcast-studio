## 1. Dedup response and measurement

- [x] 1.1 Add nullable `articleIds` to `DedupCluster` and ask for it in the clustering prompt
- [x] 1.2 Build `candidateTopics` from `articleIds` and `selectedArticleIds`, ignoring unknown ids
- [x] 1.3 Compute `ClusterSize` in distinct sources and log the 5 largest clusters
- [x] 1.4 Raise the output token budget per candidate from 90 to 100

## 2. Storage

- [x] 2.1 Add migration V90 with the nullable `topic` column on `episode_candidate_articles`
- [x] 2.2 Add `topic` to `EpisodeCandidateArticle`, `EpisodeCandidate` and the `insertIgnore` query
- [x] 2.3 Carry `candidateTopics` through `DedupFilterResult`, `LlmPipeline` and `EpisodeService`

## 3. Tests

- [x] 3.1 Cover topic mapping, source-based sizes, missing `articleIds` and the token budget in `TopicDedupFilterTest`
- [x] 3.2 Cover topic persistence in `EpisodeCandidateArticleTest`, `EpisodeServiceTest` and `LlmPipelineTest`
- [x] 3.3 Run `mvn test`
