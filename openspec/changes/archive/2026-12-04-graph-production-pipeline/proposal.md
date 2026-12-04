# Proposal

## Why

The spike `spring-ai-agent-pipeline-spike` ran the pipeline as a Spring AI Agent graph next to `PipelineRunner`, for sandbox runs only. On the same article set the graph runs scored 0.89 on the judge against 0.79 for the runner (2 runs each), at a comparable cost. A crash during compose resumed without repeating any finished step (see `knowledge/evals/spring-ai-agent-graph-vs-pipeline-runner.md`). The decision is to make the graph the only pipeline. Keeping two implementations of every step doubles the code and the tests for no gain.

## What Changes

- `PipelineRunner` stays the single entry point (`RunSpec` in, `RunResult` out), but runs every episode run as a graph with checkpoints. The run id is the episode id.
- The graph covers every run route: window, focus and article-set input; Deliver, Review and Sandbox outcomes; every `ResumePoint`. A preview (Transient) runs the same stages without an episode or a checkpoint.
- A retry resumes the episode's checkpoint when there is one. Without one (a failure after the graph, such as TTS, or an episode from before this change) it starts the graph at the step its `ResumePoint` names, as today.
- The agent steps become the only implementation of research and compose: the research agent and the compose validation loop. Scoring and dedup keep `RetryingJsonAnswerCaller`, because it retries provider errors and the JSON answer agent does not; the JSON answer agent is removed. **BREAKING (internal):** `RoleTagValidationAdvisor`, `ResearchPlanner`, `AgentJsonAnswerCaller` and the swap seams (`TaggedScriptGenerator`, `JsonAnswerCaller`, `WebResearch` as optional context fields) are removed.
- The sandbox-only graph code goes: `EpisodeGraphRunner`, `EpisodeGraphController` and its `/graph-runs` endpoints. Experiments run through `PipelineRunner` as before.
- Stage progress events for the dashboard come from the graph nodes, with the same stage names.

Out of scope: moving the production review flow onto the graph interrupt (review stays status-based, see design), A2A, chat memory.

## Capabilities

### New Capabilities
- `graph-orchestrated-pipeline`: every episode run executes as a checkpointed graph of agent steps, with checkpoint-based retry.

### Modified Capabilities

## Impact

- `PipelineRunner`, `LlmPipeline`, `PodcastService` retry, `ExperimentService`, the scoring, dedup, research and compose classes, and their tests.
- Removed: the classes listed above, the `/graph-runs` endpoints and their tests.
- No migration: the `agent_checkpoint` table from the spike (V89) is reused.
- README: the pipeline section describes the graph.
