## Context

The clustering call returns clusters with at most 3 `selectedArticleIds`. The real number of articles and sources behind a topic is not recorded anywhere, so trending topics cannot be measured or later used as a ranking signal.

## Goals / Non-Goals

**Goals:**
- Record each candidate's cluster topic so cluster size can be computed per episode.
- Log the largest clusters at generation time.

**Non-Goals:**
- Ranking, selection or composer changes.
- Topics for candidates the already-covered gate excluded.

## Decisions

- **`articleIds` per cluster, nullable.** The model lists all members. A response without the field must still parse, so the type is `List<Int?>?`. Topics are read from `articleIds` plus `selectedArticleIds`, so a selected id missing from the member list still gets a topic.
- **Topic stored per candidate row** in `episode_candidate_articles.topic` (nullable `TEXT`, V90), not in a separate cluster table. Cluster size is then a `GROUP BY topic` over one episode's rows.
- **Size counted in sources.** Several posts from one feed are one voice, so `ClusterSize` carries both sources and articles, sorted by sources then articles.
- **Token budget 90 to 100 per candidate**, as each candidate id now appears once more in the response.
- **First topic wins** when a model places a candidate in two clusters, and ids outside the candidate set are ignored.

## Risks / Trade-offs

- Gate-excluded candidates have no topic, so cluster size undercounts topics the gate removed. Accepted as a known gap.
- The model may omit or mis-list `articleIds`. Parsing stays tolerant and the selection fallback keeps labelling working.
