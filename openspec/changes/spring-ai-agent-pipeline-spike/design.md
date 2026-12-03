# Design

## Context

`PipelineRunner.run` dispatches on `RunSpec`, `RunInput` and `ResumePoint` and returns a `RunOutcome` (Deliver, Review, Sandbox, Transient). Stage logic lives in `LlmPipeline`: aggregate, cost gate, score and summarize, eligibility, dedup, pre-compose research, compose, and `EpisodeService.finalizeEpisode`. Resume today goes through `PodcastService.detectResumePoint` (full pipeline, compose, or post-compose). Every LLM call goes through `CachingChatModel`, built by `ChatClientFactory.createForModel` with an `LlmCallAttribution`, and writes `llm_call` rows.

Spring AI Agent 0.8.0 facts that shape the design:
- `graphAgent<I,O>{}` has no model. Nodes are `node(name){(in, ctx)->out}` with `edge`, `transformingEdge`, `start` and `end`.
- `interrupt<T,R>(name){payload}` pauses a run. `resumeResult(runId, answer)` resumes it.
- `modelGraphAgent` takes a chat model or `ModelAccessor`, with tools, `callModel`, `callModelStructured<T>` and `ToolCallLoop`. `ChatClientAgent.of(chatClient, Type)` gives a typed single call.
- `CheckpointFeature(store)` works on the top-level agent only. A snapshot is saved after each completed node and deleted on success. Resume re-executes the interrupted step, so nodes must be idempotent.
- Parallel nodes are atomic and do not propagate ThreadLocals. Node input and output must be Jackson-serializable.
- There is no Spring Boot starter.

## Goals / Non-Goals

**Goals:**
- Measure whether graph orchestration is simpler than `PipelineRunner`.
- Measure resume after a crash and after a review pause.
- Measure quality and cost of agent-shaped research, compose, score, dedup and recap.

**Non-Goals:**
- Replacing `PipelineRunner` as the default.
- A2A, `SessionFeature` and chat memory.
- Publishing from graph runs.

## Decisions

**Run next to the runner, sandbox only.** The API is experimental. `PipelineRunner` stays the default. A run selects the graph with `orchestrator: graph`, accepted for sandbox runs only and rejected otherwise. Alternative: switch the default. Rejected, because a failed experiment would then hit real episodes.

**Nodes carry ids, not entities.** Node outputs hold the episode id, article ids and small value types. Data stays in the database. Snapshots stay small and serialize with Jackson 3. Alternative: pass entities between nodes. Rejected, because snapshots would grow and entities carry persistence state.

**Idempotent nodes call existing services.** Each node calls the same service the runner calls. Because resume re-runs the interrupted node, each node reads its input from the database by id and writes the same result when it runs twice.

**`SqliteCheckpointStore`.** A new table `agent_checkpoint` (Flyway migration V89) holds `session_id`, `run_id`, a JSON `state` column and `updated_at`, with a unique key on session id and run id. The store implements `save`, `getLatestSnapshot` and `delete`. It uses the Spring `JsonMapper`. The SQLite write-contention rules apply to its writes.

**Per-user models through a custom `ModelAccessor`.** The accessor builds the model call through `ChatClientFactory` and `CachingChatModel`, so `llm_call` attribution and OpenRouter cost recording keep working. The episode id and article id travel as run attributes and map to `LlmCallAttribution`. Alternative: give the agent a plain `ChatModel`. Rejected, because it bypasses attribution, the cache and cost recording.

**No `AgentNodes.parallel` in orchestration.** Parallel nodes do not propagate ThreadLocals, and the attribution and transaction context depend on them. Scoring concurrency (Semaphore and async) stays inside the score node.

**Review as an interrupt.** After compose, when review is required, the graph interrupts. Approve calls `resumeResult`, then text-to-speech runs. The episode status stays `PENDING_REVIEW` while paused. Compose does not run again because the snapshot holds the completed compose node.

**Phased scope.** Phases 1 to 5 replace orchestration only and keep stage logic. Phases 6 to 8 replace single stages with agent-shaped steps behind the same graph. Each measuring phase (5 and 9) ends with an entry in `knowledge/`.

**Agent-shaped steps.**
- Research: `modelGraphAgent` with Tavily as a tool in a `ToolCallLoop`. The model chooses and refines queries under a call budget.
- Compose: compose node, validation node, and an edge back to compose on a speaker-tag failure. This replaces `RoleTagValidationAdvisor` in the graph variant. Optional tools: episode history search and extra research.
- Score, dedup and recap: `ChatClientAgent` with typed output. The prompt-mutating retry, which stops `CachingChatModel` replaying a cached answer, becomes a `ModelCallInterceptor`.

**New capability.** No existing capability covers graph orchestration, so the specs add `agent-pipeline`.

## Risks / Trade-offs

- The API is experimental and may change between releases. Mitigation: pin 0.8.0 and confine the code to one package.
- Resume re-executes the interrupted node. A node with a side effect (an LLM call, a Tavily call) repeats its cost. The crash test in phase 5 counts the repeated work.
- Two orchestration paths exist during the spike and can drift. Mitigation: nodes call the shared services and sandbox use bounds the exposure.
- Agent-shaped steps can spend more tokens (tool loops, validation loops). Mitigation: a call budget on research and a loop cap on compose.
- The JSON snapshot couples saved runs to the node I/O types. A type change can break an old snapshot. Acceptable for a spike, because sandbox runs are disposable.
