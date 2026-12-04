# Log

Newest first. Each entry begins with `## [YYYY-MM-DD]` followed by the operation,
so recent activity reads with `grep "^## \[" knowledge/log*.md | head -10`. Past
months move unchanged into `log-archive-YYYY-MM.md` once this file grows past a
screen.

## [2026-12-04] Lint

Covered every entry. Shape, required fields, status values, indexes, wikilinks, em-dashes and edit-history wording were clean; the only dangling wikilink is still in the unchanged `log-archive-2026-09.md`. Fixed: the `evals/` index line for `spring-ai-agent-graph-vs-pipeline-runner` follows the entry's new `answers`, and `compose-reasoning-and-routing-2026-09` now says research runs as an agent and links to the migration entry. Open, each needing a decision: `evals/` holds 16 entries on four subjects (compose and episode observations, judge and scoring, pipeline experiments, pipeline architecture), past the size where a split is worth proposing; `stale_after` falls due between 2026-12-15 and 2026-12-30 for 11 entries (earliest `curiosity-hooks-ablation`, `judge-calibration-episode-209`, `server-side-web-search-on-the-jvm`); the earlier open items on `jev-decisions-endpoint.md` size, the September experiment merge, TTS cost figures that disagree, and the mutation-testing test count stand.

## [2026-12-04] Record

`evals/spring-ai-agent-graph-vs-pipeline-runner.md`: production migrated. Every run type now runs as one checkpointed graph; the final delta against `origin/main` is +1,197 and -573 lines in `src/main` (net +624), so the migration added code instead of saving it. Scoring and dedup stay on `RetryingJsonAnswerCaller` because the agent caller does not retry provider errors. Live kill tests: a run killed during TTS resumed with no new dedup, research or compose call (episode 351); one killed during research reran research (4 calls) because a node is checkpointed only when it completes (episode 352).

## [2026-12-04] Record

`evals/spring-ai-agent-graph-vs-pipeline-runner.md`: on episode 337's article set the graph agents judged 0.89 and 0.89 against 0.81 and 0.78 for the PipelineRunner (2 runs each, a signal only), with costs within noise. Resume after a crash reruns only compose once research is its own node. The framework saves no code; the user decided on 2026-12-04 to migrate production to it.

## [2026-10-30] Lint

Covered every entry, read in full. Fixed: the log's own header had the new Record entry spliced into its description sentence, so the header is restored and the Record sits below it; `tts/reasoning-directions.md` used `runs_reached_model` where every other experiment says `runs_reaching_model` and lacked `cache_bypassed`, both now present; its comparison to a pace cue claimed more than the data shows and is reworded, and `pace-reducing-steering-instructions.md` and `unanchored-opening-cues.md` now link back to it; the `method` of `models-and-apis/jev-decisions-endpoint.md` listed run (3) before runs (1) and (2) and is reordered. Shape, `stale_after` (earliest 2026-12-15), indexes, wikilinks, em-dashes and edit-history wording were otherwise clean. Open, each needing a decision: whether Reasoning directions on a speaker's first turn escape the first-turn strip described in `unanchored-opening-cues` (untested); the `evals/` split (15 entries on three subjects), the oversized `jev-decisions-endpoint.md`, the merge of the two September compose and pipeline experiments, and the TTS cost figures that disagree across `structured-output-for-scripts`, `pipeline-experiments-2026-09` and `episode-208-vs-209`, all as listed in earlier lints; `references/mutation-testing-ai-written-tests.md` still quotes about 1,800 tests; the only dangling wikilink is in the unchanged `log-archive-2026-09.md`; three `draft` entries in `references/` from 2026-09 remain unconfirmed.

## [2026-10-30] Record

`tts/reasoning-directions.md`: Inworld Reasoning on episode 308 wrote a direction for 42 of 43 chunks, mostly casting a character, and the episode ran about 8% longer; a strict reasoningContext brought length back to baseline but only softened the wording. Whether it sounds better is not yet judged.

## [2026-10-22] Lint

Covered every entry, read in full. Fixed: `models-and-apis/generated-keys-from-a-batch.md` and `narro-feed-format.md` were typed `reference` but hold measured behaviour, so they are now `finding` with a `model_version`; `prompt-rules/length-is-not-a-defect.md` said nearly every episode reaches the 40-article cap, which no longer holds since the threshold of 7 (episodes 302 and 303 used 21), so it now says so; the two stakes-first episode entries gained their experiment conditions in frontmatter. Shape, `stale_after` (earliest 2026-12-15), indexes, wikilinks, em-dashes and edit-history wording were otherwise clean. Open: `evals/` now holds 15 entries on three subjects (compose and episode observations, judge and scoring, pipeline experiments), so a split is worth proposing; `jev-decisions-endpoint.md` is 16 KB and covers scoring, dedup, gating and logging in one entry; `references/mutation-testing-ai-written-tests.md` quotes roughly 1,800 tests where the suite now has about 2,060; the only dangling wikilink is in the unchanged `log-archive-2026-09.md`.

## [2026-10-22] Record

`evals/compose-stakes-first-episode-303.md`: episode 303 (21 articles, 5 arXiv papers, 2401 words, 886 s) kept stakes-first openings, a retellable paper finding and interviewer pushback, but its rapid-fire retold 4 of 6 stories because `SubtopicPlan` bucketed per article while dedup had grouped them by topic, and it stacked numbers despite the numbers-for-the-ear rule. The fix (`subtopic-plan-by-topic`) is untested on a live episode.

## [2026-10-22] Lint

Covered every entry. Shape, required fields, status values, `stale_after` (earliest 2026-12-15), section indexes, wikilinks, em-dashes and edit-history wording were clean, including the new `prompt-rules/days-and-times.md`, which overlaps no existing entry. Open: the only dangling wikilink is in the unchanged `log-archive-2026-09.md`; `evals/` still nears the size at which a split is worth proposing.

## [2026-10-22] Record

`prompt-rules/days-and-times.md`: why the compose prompts name today's and yesterday's weekday and bar assumed times of day. A scan of 98 archived scripts found 10 assuming a time of day and wrong-weekday use only in 303 and 282.

## [2026-10-21] Lint

Covered every entry. `prompt-rules/backchannels.md` said two or three
backchannels an episode while the interview prompt now asks for at most two:
corrected, and linked to `evals/compose-stakes-first-episode-302.md`.
`models-and-apis/jev-decisions-endpoint.md` now says its 120-article sample was
taken at the then threshold of 5, since the podcast's threshold is 7. No expired
`stale_after`, orphans, section index mismatches, em-dashes or edit-history
narration found. Open: `evals/` holds 14 entries and nears the size at which a
split is worth proposing; the only dangling wikilink is in the unchanged
`log-archive-2026-09.md`.

## [2026-10-21] Record

`evals/compose-stakes-first-episode-302.md`: episode 302, the first composed
with the stakes-first rules after rescoring with the rubric and a threshold of 7,
used 21 articles and no arXiv papers (episode 301: 35 articles, 14 papers) and
showed so-what questions, stakes before mechanism and a thematic rapid-fire. One
episode, no judged score, listener verdict pending. Also records that renaming
subtopics sends already-scored articles into "Other", which cost episode 301 14
of its 35 articles.

## [2026-10-21] Record

`evals/newsworthiness-rubric-episode-299.md`: rescoring episode 299's 70
candidates with a listener-interest rubric cut papers at 7+ from 23 to 6, but
total volume at 7+ only fell from 36 to 20, since 22 to 27 candidates sit at 6.
Volume falls only with the relevance threshold at 7. No script-quality
measurement yet.

## [2026-10-20] Record

`references/decision-model-and-eu-hosting-alternatives.md`: HostYourAI also
runs a Jev-SDK-compatible EU decision API; only Loes Beslis (16K context,
€0.15 per 1M) can carry the dedup gate's shared state. Repriced at HostYourAI
rates, episode 297 would have cost about €1.42 instead of $0.55, almost all of
it in scoring.

## [2026-10-20] Lint

Checked the new `references/decision-model-and-eu-hosting-alternatives.md`
against the bundle: shape, `stale_after`, wikilinks, section index line and
em-dashes are clean, and its figures (1,676 median input tokens, about 93
candidates per chunk, the 2026-09-21 outage, one provider for Jev) agree with
`jev-decisions-endpoint` and `openrouter-routing`. Both already link to it or
are linked from it; no contradictions found. The open items from the 2026-10-19
lint are unchanged. The OpenRouter EU 403 on this account is not in the bundle,
so the EU-hosting section cannot reference it.

## [2026-10-20] Record

`references/decision-model-and-eu-hosting-alternatives.md`: Clef and Clef-flash
are callable on OpenRouter's decisions endpoint with Jev's request shape and
more than one provider, but cap a request at 64 questions; HostYourAI serves
DeepSeek V4.1 Flash in the EU at several times the current scoring cost. Desk
research only; nothing was called.

## [2026-10-19] Lint

Full read of all 41 entries (the previous pass had only checked mechanics).
Shape, required fields, status values, `stale_after`, wikilinks, section and
entry indexes, em-dashes and edit-history wording were clean; no new
contradictions found. Added a cross-reference from `jev-decisions-endpoint` to
the new stale-development entry. Still open, each needing a decision: merge or
narrow `compose-reasoning-and-routing-2026-09` and `pipeline-experiments-2026-09`
(same question); `source-yield-2026-09` is a database finding in `evals/`;
compose and TTS cost figures in `structured-output-for-scripts` (8 and 50
cents) disagree with `pipeline-experiments-2026-09` and `episode-208-vs-209`;
`generated-keys-from-a-batch` and `narro-feed-format` are typed `reference`
though they record measured behaviour of a driver and a feed; three `draft`
entries in `references/` dating from 2026-09 are unconfirmed.

## [2026-10-19] Record

`models-and-apis/development-date-extraction-for-stale-news.md`: with
`developmentDate` in the scoring prompt, eligibility dropped 21 stale
developments (guides republished 2026-10-17 about events from Aug and Sep) in
both runs of the episode 296 window, and episode 297 no longer opened with the
auto-mode story. Extraction precision and recall are not measured.

## [2026-10-04] Lint

Mechanical pass over all 39 entries: shape, required fields, status values,
`stale_after`, wikilinks, section and entry indexes, em-dashes and edit-history
wording were clean. The September log moved unchanged to
`log-archive-2026-09.md`. Not done: a contradiction and overlap read of every
entry in full; only the new entry was checked against its neighbours.

## [2026-10-04] Record

`evals/focus-episode-from-external-briefing.md`: how focus episode 285 was
steered from a written briefing. The pipeline does not take the briefing as
input; the feedback recompose did, and removed the eight unrelated window
articles from the script (keyword check only). The articles stay linked, and
pasting markdown as the script is invalid because the format is tagged dialogue.

