## 1. Graph as the pipeline

- [x] 1.1 Add `PipelineGraphFactory` with the routed graph for every `RunSpec` route (design 2), with the progress events in the nodes (design 7).
- [x] 1.2 Run every episode run in `PipelineRunner` through the graph with `CheckpointFeature`, run id = episode id; preview without a checkpoint (design 6).
- [x] 1.3 Retry: resume the checkpoint when present, otherwise start at the `ResumePoint` step (design 3). Remove the checkpoint when a run completes or its episode is deleted.
- [x] 1.4 Move the `PipelineRunner` tests to the graph routes; add a test per route, a crash-resume test and a checkpoint read-back test for every node output type.

## 2. Agent steps as the only implementation

- [x] 2.1 Research: `AgentWebResearch` replaces `ResearchPlanner`; remove the `WebResearch` seam.
- [x] 2.2 Compose: `AgentScriptGenerator` replaces `RoleTagValidationAdvisor`; remove the `TaggedScriptGenerator` seam.
- [x] ~~2.3 Scoring and dedup: `AgentJsonAnswerCaller` replaces `RetryingJsonAnswerCaller`~~. Not done: the agent caller does not retry provider errors, so scoring and dedup stay on `RetryingJsonAnswerCaller`; the agent caller and the `JsonAnswerCaller` seam are removed.
- [x] 2.4 Remove `EpisodeGraphRunner`, `EpisodeGraphController`, the sandbox graph factory and their tests.

## 3. Verify

- [x] 3.1 Full test suite green.
- [x] 3.2 Live: a manual run with audio, a crash during compose and a retry, an experiment.
- [x] 3.3 UI check through a subagent with Playwright: generate, progress, review, retry, experiments.
- [x] 3.4 Update the `spring-ai-agent` skill and the knowledge entry.
