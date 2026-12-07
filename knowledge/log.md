# Log

Newest first. Each entry begins with `## [YYYY-MM-DD]` followed by the operation,
so recent activity reads with `grep "^## \[" knowledge/log*.md | head -10`. Past
months move unchanged into `log-archive-YYYY-MM.md` once this file grows past a
screen.

## [2026-12-07] Lint

Covered every entry. Shape, required fields, status values, section indexes against each `answers` line, wikilinks (including every link in `jev-decisions-endpoint.md`), em-dashes and edit-history wording were clean; no `stale_after` has passed. Fixed: the `method` of `models-and-apis/jev-decisions-endpoint.md` said three runs but lists four; October moved unchanged to `log-archive-2026-10.md` because `log.md` was past a screen. Open, each needing a decision: split `jev-decisions-endpoint.md` (19 KB, now covering scoring gate, already-covered gate, follow-up question, logging, calling); that entry says Jev flags 4 of 40 fresh candidates at `noul >= 0.8` while its own table shows 5 of 40 at both summary lengths; `stale_after` falls due 2026-12-15 to 2026-12-30 for 12 entries (earliest `curiosity-hooks-ablation`, `judge-calibration-episode-209`, `server-side-web-search-on-the-jvm`); `evals/` holds 16 entries on four subjects; the September experiment merge, the disagreeing TTS cost figures, the mutation-testing test count and the unconfirmed `draft` entries stand as before; the only dangling wikilink is in the unchanged `log-archive-2026-09.md`.

## [2026-12-07] Record

`models-and-apis/jev-decisions-endpoint.md`: on episode 355 the already-covered gate dropped follow-ups on the week's biggest topics. Two single-proposition rewrites failed (one dropped all 12 flagged candidates including repeats, one let repeats through at 0.65 and 0.75). A separate "reports a development no covered topic describes" question separated repeats (0.16 to 0.32) from follow-ups (0.66 to 0.77) and is adopted as a second question. The dull episode was a gate effect, not a ranking one; cluster size is now stored per candidate.

## [2026-12-04] Lint

Covered every entry. Shape, required fields, status values, indexes, wikilinks, em-dashes and edit-history wording were clean; the only dangling wikilink is still in the unchanged `log-archive-2026-09.md`. Fixed: the `evals/` index line for `spring-ai-agent-graph-vs-pipeline-runner` follows the entry's new `answers`, and `compose-reasoning-and-routing-2026-09` now says research runs as an agent and links to the migration entry. Open, each needing a decision: `evals/` holds 16 entries on four subjects (compose and episode observations, judge and scoring, pipeline experiments, pipeline architecture), past the size where a split is worth proposing; `stale_after` falls due between 2026-12-15 and 2026-12-30 for 11 entries (earliest `curiosity-hooks-ablation`, `judge-calibration-episode-209`, `server-side-web-search-on-the-jvm`); the earlier open items on `jev-decisions-endpoint.md` size, the September experiment merge, TTS cost figures that disagree, and the mutation-testing test count stand.

## [2026-12-04] Record

`evals/spring-ai-agent-graph-vs-pipeline-runner.md`: production migrated. Every run type now runs as one checkpointed graph; the final delta against `origin/main` is +1,197 and -573 lines in `src/main` (net +624), so the migration added code instead of saving it. Scoring and dedup stay on `RetryingJsonAnswerCaller` because the agent caller does not retry provider errors. Live kill tests: a run killed during TTS resumed with no new dedup, research or compose call (episode 351); one killed during research reran research (4 calls) because a node is checkpointed only when it completes (episode 352).

## [2026-12-04] Record

`evals/spring-ai-agent-graph-vs-pipeline-runner.md`: on episode 337's article set the graph agents judged 0.89 and 0.89 against 0.81 and 0.78 for the PipelineRunner (2 runs each, a signal only), with costs within noise. Resume after a crash reruns only compose once research is its own node. The framework saves no code; the user decided on 2026-12-04 to migrate production to it.
