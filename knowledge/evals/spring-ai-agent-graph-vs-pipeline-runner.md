---
okf_version: "0.2"
type: experiment
title: The Spring AI Agent graph pipeline matches the PipelineRunner on quality and adds resume, but saves no code
answers: deciding whether to migrate or extend the graph agent pipeline, or asking what the Spring AI Agent framework replaces and what it leaves to us
status: draft
generated:
  by: claude-sonnet-5-5
  at: 2026-12-04T00:00:00Z
method: >
  Spike on branch spike/spring-ai-agent-pipeline (Spring AI Agent 0.8.0, Spring AI
  2.1.0). A/B through the experiments API on the article set of episode 337, two
  runs per variant, LLM cache bypassed, all four runs reached the model. Crash test
  with kill -9 during compose, startup marking the episode FAILED, then
  POST /graph-runs/{id}/resume. Figures read from the comparison endpoint and the
  episode rows on 2026-12-03 and 2026-12-04.
model_version: Spring AI Agent 0.8.0, Spring AI 2.1.0, 2026-12-04
stale_after: 2027-03-04T00:00:00Z
---

# The Spring AI Agent graph pipeline matches the PipelineRunner on quality and adds resume, but saves no code

The coding rules for the framework are in the project skill
`.claude/skills/spring-ai-agent/SKILL.md`. The change is
`openspec/changes/spring-ai-agent-pipeline-spike/`.

**Varied:** the pipeline implementation. Baseline is the `PipelineRunner`. The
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

The agent package added about 1,000 lines of main code while the old path (about
620 lines) remained. The framework replaces only the loops: retry, tool loop and
validation loop. It does not replace the domain logic: prompts, validation, cost,
attribution and the cache. It adds glue: a model accessor, `RunException`
unwrapping, interrupts and a checkpoint store. There is no code saving. The gains
are checkpoints and resume, the review interrupt and agentic research.

## Decision

On 2026-12-04 the user decided to migrate the production pipeline to the graph
agents. See also [[pipeline-experiments-2026-09]] for the earlier runner experiments
and [[evaluation-run-cache-bypass]] for the cache bypass.
