---
okf_version: "0.2"
type: experiment
title: The Spring AI Agent graph pipeline matches the old PipelineRunner on quality, adds resume, and costs about 620 more lines of main code
answers: asking why the production pipeline runs as a Spring AI Agent graph rather than plain code or one general-purpose agent, what the migration measured and cost in code, or what the framework replaces and what it leaves to us
status: draft
generated:
  by: claude-sonnet-5-5
  at: 2026-12-04T00:00:00Z
method: >
  Spike on branch spike/spring-ai-agent-pipeline (Spring AI Agent 0.8.0, Spring AI
  2.1.0). A/B through the experiments API on the article set of episode 337, two
  runs per variant, LLM cache bypassed, all four runs reached the model. Crash test
  with kill -9 during compose, startup marking the episode FAILED, then
  POST /graph-runs/{id}/resume. Production verification on 2026-12-04 by a manual
  run (episode 350) and kill tests during TTS (351) and research (352) followed by a
  retry. Code size from `git diff --shortstat origin/main...HEAD -- src/main`.
  Figures read from the comparison endpoint and the episode rows on 2026-12-03 and
  2026-12-04.
model_version: Spring AI Agent 0.8.0, Spring AI 2.1.0, 2026-12-04
stale_after: 2027-03-04T00:00:00Z
---

# The Spring AI Agent graph pipeline matches the old PipelineRunner on quality, adds resume, and costs about 620 more lines of main code

The coding rules for the framework are in the project skill
`.claude/skills/spring-ai-agent/SKILL.md`. The spike is the OpenSpec change
`spring-ai-agent-pipeline-spike` and the production migration is
`graph-production-pipeline`, both in `openspec/changes/archive/`.

**Varied:** the pipeline implementation. Baseline is the old `PipelineRunner`. The
variant is the graph agents: a research agent (tool loop over Tavily) and a compose
validation loop.
**Held fixed:** article set (episode 337), models, prompts.
**Runs:** 2 per variant, 4 in total, all reached the model. LLM cache bypassed.
n=2 per side is a signal, not proof.

## A/B result

| variant | episodes | judge | total cost (cents) | compose | words |
|---|---|---|---|---|---|
| baseline | 341, 342 | 0.81, 0.78 (mean 0.79) | 3.77, 3.57 | 123 s, 101 s | 2059, 1789 |
| graph-agents | 343, 344 | 0.89, 0.89 | 3.08, 4.05 | 70 s, 111 s | 1791, 2179 |

- Baseline research is one research-plan call and 15 sources.
- The graph research agent made 4 and 2 model calls (0.15 and 0.09 cent, 5 s and
  4 s) and also found 15 sources.
- Neither variant needed speaker-tag corrections.
- Judge scores favour the graph variant by about 0.1, but with two runs per side
  this is a signal only.
- Cost and compose time differences are within run-to-run noise.
- The experiments API first reported the graph runs' compose cost as 0 and 1.0
  cents. Usage was summed by folding from `TokenUsage(0,0)`, which dropped the
  provider-reported cost. Fixed in commit bd8b053; the figures above are the
  corrected totals.

## Resume after a crash

Process killed with `kill -9` during compose, startup marks the episode FAILED,
then `POST /graph-runs/{id}/resume`.

- Research inside the compose node (episode 346): research ran again on resume, 2
  extra calls, about 0.1 cent.
- Research as its own checkpointed node (episode 349, commit 2176a94): only compose
  ran again.
- The same commit fixed a checkpoint bug: `PastEpisodeMatch.isFocusEpisode`
  serialized as `focusEpisode` and could not be read back.

## Full graph run

Episode 345 scored and deduped 23 articles through the `ChatClientAgent` JSON
caller without errors (judge 0.67). It is a single run on a different article set
and is not comparable with the A/B.

## Code size

The final delta against `origin/main` is 33 files changed in `src/main`, 1,197
insertions and 573 deletions (net +624 lines), and 1,052 insertions and 484
deletions in `src/test`. The old research planner, tagged script generator and
role-tag advisor are gone, and the spike's `/graph-runs` endpoints and graph runner
were removed once every run type moved onto one graph. The graph factory and its types
(about 480 lines), the checkpoint store, the research agent, the compose agent and
the search tool make up most of the added code.

The agent caller for scoring and dedup was kept out of production: both stages stay
on `RetryingJsonAnswerCaller`, because the agent caller retries an unparseable
answer but not a provider error. The framework replaces only the loops (tool loop
and validation loop). It does not replace the domain logic: prompts, validation,
cost, attribution and the cache. It adds glue: a model accessor, `RunException`
unwrapping and a checkpoint store. The gains are checkpoints and resume and
agentic research, not less code.

## Production verification

Checked on 2026-12-04.

- Episode 350: a manual run reached GENERATED and its checkpoint was removed.
- Episode 351: killed during TTS, then retried. It resumed at POST_COMPOSE with no
  new dedup, research or compose call.
- Episode 352: killed during research, then retried. Dedup did not run again.
  Research ran again (4 calls), because a node is checkpointed only when it
  completes.
- The dashboard showed no console errors.

## Why not one general-purpose agent instead

A single tool-calling agent given the pipeline's context could run the same steps,
but the pipeline's order is fixed (score, dedup with its gate, research, compose,
TTS), so the hard part is not choosing the next step. Such an agent could skip or
reorder the steps that protect an episode (dedup, the cost gate), re-reads its
whole context on every step where each stage now sees only its own input, is not
reproducible enough for A/B runs through the experiments API, and cannot resume
mid-run. The open-ended part of the pipeline already runs as an agent loop: the
research node, with a search budget. Measured against the pipeline on one
episode, Claude Code given the raw articles and a one-page brief lost 16 of 18
blind comparisons at about ten times the LLM cost: see
[[general-purpose-agent-vs-pipeline]].

The alternative to the graph is plain code, not an agent. The old PipelineRunner
was that, at equal quality and about 620 fewer lines; the graph is kept for
checkpoints and resume. Spring's own ModelGraphAgent post (2026-12-09) draws the
same line: "If the control flow is not the hard part of your problem, ordinary
code calling a model is simpler, and you should prefer it," with an open tool loop
"exactly what you want" for problems whose steps nobody can predict. The post also
states the API is not final on its way to Spring AI 3.0.

## Decision

On 2026-12-04 the user decided to migrate the production pipeline to the graph
agents, and the migration is done: every run type runs as one checkpointed graph
and the spike's sandbox-only graph orchestrator is gone. Review is status-based,
with no interrupt. See also [[pipeline-experiments-2026-09]] for the earlier runner
experiments and [[evaluation-run-cache-bypass]] for the cache bypass.
