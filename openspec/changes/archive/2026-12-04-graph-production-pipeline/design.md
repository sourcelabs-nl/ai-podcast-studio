# Design

## Context

`PipelineRunner.run(RunSpec)` is the single entry point for every run. It branches on the input (window, focus, article set), the `ResumePoint` and the outcome, and calls `LlmPipeline` stages. The spike added a separate graph (`EpisodeGraphAgentFactory`, `EpisodeGraphRunner`) for sandbox runs, plus agent versions of research, compose and JSON parsing behind swap seams.

## Decisions

**1. `PipelineRunner` keeps its contract; its body becomes a graph.** Callers (`PodcastService`, `ExperimentService`, the scheduler) keep building a `RunSpec`. A new `PipelineGraphFactory` builds the graph for a spec. This keeps the change inside the runner and leaves every route's caller untouched. Alternative rejected: one graph class per purpose, which multiplies near-identical graphs.

**2. One graph, routed at the start.** Steps: `select-window`, `select-focus`, `load-linked` (resume at compose), `load-article-set`, `dedup`, `research`, `compose`, then one outcome step: `deliver`, `rewrite-for-review` or `sandbox`. A `finalize-existing` step covers `ResumePoint.POST_COMPOSE`. The start edges choose the first step from the spec. Per-run values (spec, config, progress callback) are captured by the node lambdas through a context object and never reach the checkpoint, as in the spike.

**3. Retry: checkpoint first, `ResumePoint` as fallback.** A run that failed inside the graph has a checkpoint, and retry resumes it. A failure after the graph (TTS, publishing) or an episode from before this change has none: then `detectResumePoint` picks the start step, as today. So `ResumePoint` stays, as the entry choice for a fresh graph. Removing it would break TTS retries.

**4. Agent steps replace the old implementations of research and compose directly.** Research and compose take the agent implementations as their only dependency: `AgentWebResearch`, `AgentScriptGenerator`. Scoring and dedup keep `RetryingJsonAnswerCaller`: it retries provider errors with backoff, and the JSON answer agent retries only answers that do not parse, so replacing it would let a transient provider error fail scoring or dedup. The JSON answer agent is removed. The interfaces that existed only to swap implementations go, and so do the optional context fields.

**5. Review stays status-based.** Production review uses `PENDING_REVIEW` plus approve and discard endpoints that trigger TTS. Moving it onto the graph interrupt changes those endpoints and the dashboard. That is a separate change. The graph ends after `deliver`, which sets `PENDING_REVIEW` when review is required, as `finalizeEpisode` does today.

**6. Preview runs the graph without a checkpoint.** A preview has no episode, so it gets no run id and no `CheckpointFeature`. It reuses the selection and compose steps.

**7. Progress from the nodes.** The progress reporter of `PipelineRunner` moves into the graph context. Nodes emit the same stage names (`dedup_saved`, `script_saved`, `marking_processed`, `generating_recap`), and `LlmPipeline` keeps reporting its own stages through the callback.

## Risks / Trade-offs

- Checkpoint state must survive Jackson: every node output is a plain data class, and a test reads back every output type through `SqliteCheckpointStore`. The spike hit this with an `is`-prefixed field.
- A checkpoint left by a run that failed and is never retried stays in `agent_checkpoint`. It is small, one row per episode. Deleting the episode or a successful retry removes it.
- The A/B comparison with the old path is no longer possible. The spike results are recorded in `knowledge/`.
- Spring AI Agent 0.8.0 is experimental: an API change touches `PipelineGraphFactory` and the agent classes only.
