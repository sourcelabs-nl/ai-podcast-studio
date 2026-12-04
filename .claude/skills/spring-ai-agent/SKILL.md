---
name: spring-ai-agent
description: Rules and verified behaviour of Spring AI Agent (org.springframework.experimental.ai, graph agents, checkpoints, ModelGraphAgent, ChatClientAgent) in this project. Consult BEFORE writing or changing code that uses graphAgent, modelGraphAgent, ChatClientAgent, CheckpointFeature or CheckpointStore, and when reviewing files under com.aisummarypodcast.agent.
---

# Spring AI Agent

Experimental library, version 0.8.0, built on Spring AI 2.1.0, Spring Boot 4.2.0 and Jackson 3. Planned to merge into Spring AI 3.0 (May 2027). The API can change between 0.x releases: keep its use behind our own classes in `com.aisummarypodcast.agent`.

Every episode run executes as one checkpointed graph. Each rule below says how it was established: **verified** (a test in this repository asserts it), or **documented** (read in the library's README, DESIGN.md or sources, not yet tested here).

## Setup

- Artifacts on Maven Central, groupId `org.springframework.experimental.ai`: `spring-ai-agent` (core, graph agents, Kotlin DSL), `spring-ai-agent-checkpoint`, `spring-ai-agent-test` (test scope, `ScriptedChatModel`). Version in the `spring-ai-agent.version` property. **Verified** (resolves, brings Jackson 3 only).
- There is no Spring Boot starter and no auto-configuration. The library creates no beans: build agents yourself. **Documented.**
- Kotlin DSL entry points live in `org.springframework.ai.agent.graph`: `graphAgent<I, O> { }` (no model) and `modelGraphAgent<I, O>(chatModel or modelAccessor) { }`. **Verified** (`graphAgent`).

## The episode pipeline graph

- `PipelineRunner` keeps its `RunSpec` contract. Every run type runs as one checkpointed graph, built by `agent/PipelineGraphFactory.kt` (node and edge types in `agent/PipelineGraphTypes.kt`). **Verified** (`PipelineRunnerTest`, live runs).
- Start edges route to `select-window`, `select-focus`, `load-linked`, `load-article-set` or `finalize-existing`. Then come dedup, research, compose and one outcome step: `deliver`, `sandbox` or `rewrite-for-review`. `nothing-to-compose` deletes the placeholder episode, or fails the run on a retry. A preview is a one-node graph. **Verified.**
- The run id is session `episode-pipeline`, key `episode-<id>`, so resuming needs no stored run id. **Verified.**
- Review is status-based (`PENDING_REVIEW`, approved or discarded through the review API). The graph has no interrupt. A graph episode parked at a status the regular flow also uses is exposed to the regular endpoints, so guard those on the episode's purpose. **Verified.**

## Graphs

- `node<I, O>(name) { input -> output }` runs arbitrary Kotlin. Capture services in the lambda. Chain with `start then a then b then end`. **Verified.**
- Conditional edges are tested in the order they were added, so put the conditional exit before the plain edge: `transformingEdge(select, stop, { it.ids.isEmpty() }) { it.episodeId }` then `edge(select, next)`. **Verified** (nothing-to-compose paths).
- Edge conditions and transformers must be pure, because resume replays them. **Documented.**
- Graph nodes are synchronous. Call our `suspend` stages with `runBlocking` inside the node, and run the agent inside `runInterruptible(Dispatchers.IO)` (see Cancellation). **Verified.**
- Per-run values that never change (podcast, window, run configuration) are captured by the node lambdas through a context object, so they never land in a checkpoint. On resume, rebuild that context from the episode and build a fresh agent. **Verified.**
- Ids passed between nodes lose their order when reloaded with `findAllById`. Re-sort by the id list. **Verified.**
- Cycles are allowed up to 100 iterations per agent. Fork/join edges are not supported: use `parallel(...)`. **Documented.**
- Do not use `AgentNodes.parallel` / `parallel(...)` where tracing or logging context matters: it does not propagate ThreadLocals. A parallel node is also atomic for checkpoints: it re-runs as a whole. **Documented.**

## Checkpoints and resume

- Persist checkpoints with `SqliteCheckpointStore` (table `agent_checkpoint`, one row per run). Never use the library's `InMemoryCheckpointStore` or `FileCheckpointStore` in the application: they do not fit the database-backed, restart-safe model. **Verified** (`SqliteCheckpointStoreTest`).
- Enable `CheckpointFeature(store)` on the top-level agent only; a subagent with its own CheckpointFeature fails. **Documented.**
- A snapshot is saved after every completed node, never inside one. **Verified.**
- Resume by calling `agent.result(input, sameRunIdentification)` on a freshly built agent. It continues after the last completed node; completed nodes do not run again. **Verified.**
- The node that was running when the run failed runs again on resume. Everything it does runs again, so every node must be idempotent, and expensive or paid work gets its own node. Research is a node before compose, so a crash during compose resumes without researching. A crash during research runs research again (episode 352: dedup did not re-run, research made 4 calls again), because a node is checkpointed only when it completes. **Verified** (live kill tests, episodes 351 and 352).
- A node's output lands in the checkpoint as JSON through the injected Spring `JsonMapper`. Keep it a plain Kotlin data class and pass ids and small values, never entities. **Verified.**

### Checkpoint lifecycle

- A run that is not a retry deletes any stale checkpoint for its run id first, so it starts clean.
- A retry resumes the checkpoint when one exists. Otherwise it starts at its `ResumePoint`, derived from the episode's persisted state (finalize when a script exists, compose when articles are linked, otherwise the full run).
- On success the checkpoint is deleted.
- On failure the checkpoint is kept only for window or focus input with the Deliver outcome. It is dropped for article-set input, the Review and Sandbox outcomes, and `NothingToComposeOnRetryException`, because those runs cannot be retried from a checkpoint.
- `fail()` marks the episode failed before the guarded checkpoint delete runs, so a failing delete cannot leave the episode in `GENERATING`.
- `EpisodeCheckpointCleaner` (`@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)`) removes the checkpoint when an episode is deleted. `EpisodeCheckpointCleanerIntegrationTest` covers it. **Verified.**
- A failed run surfaces as `RunException`, which carries the `RunIdentification` and the node's exception as its cause. Rethrow the cause so the caller sees the stage's own failure message. **Verified.**
- After a crash, startup sets the `GENERATING` episode to `FAILED`, and a retry resumes the checkpoint. **Verified** (episode 351, killed during TTS, resumed at `POST_COMPOSE` with no new dedup, research or compose call).

## Cancellation

- Agent runs block their thread. `withContext(Dispatchers.IO)` around `result()` never interrupts it, and `runBlocking` inside a node starts a Job that is not a child of the caller. Run the agent in `runInterruptible(Dispatchers.IO)`: cancelling the coroutine interrupts the thread, the node's `runBlocking` cancels its body, and the interrupt arrives wrapped in `RunException`. **Verified** (`AgentWebResearchTest`).
- Only an `InterruptedException` or `CancellationException` in the cause chain, or an inactive caller coroutine, counts as cancellation (`agent/Interrupts.kt`, `isCancellationOfCaller`). Do not treat `InterruptedIOException` or `SocketTimeoutException` as cancellation: a timed-out provider call fails the episode. **Verified.**
- On cancellation rethrow `CancellationException` and do not fail the episode: the run did not fail. The interrupt flag can be lost on the way up, so `WebSearchTool` also takes an `isCancelled` signal (the caller's Job) and stops searching when it is set. **Verified** (`AgentWebResearchTest`).

## Model calls and cost recording

- `modelGraphAgent` accepts any `ChatModel`, and a `ChatModel` wrapper sees every call, so `CachingChatModel` keeps recording `llm_call` rows. Build the agent per run, because the model is fixed when the agent is built. **Documented.**
- Graph model nodes do not pass through a `ChatClient` advisor chain. Use `ChatClientAgent.of(chatClient, Type::class.java)` or a `ModelAccessor` wrapping a `ChatClient` when an advisor must run. **Documented.**
- Reactor is still on the classpath through Spring AI; synchronous `result()` does not use the streaming path. **Documented.**
- `ModelGraphAgent.builder(graph, chatModel)` takes its default options from `chatModel.getOptions()`. The recording model from `ChatClientFactory.createChatModel` has none, so pass a `SimpleModelAccessor` subclass that overrides `getDefaultOptions()` with the stage's `OpenAiChatOptions` (model, temperature, then `withRoutingAndReasoning`). The agent adds its tools to those options. **Verified** (`AgentWebResearchTest`).
- Every agent has an iteration limit: `GraphWalker.MAX_ITERATIONS` counts node executions, nested graphs included, default 100, and fails the run past it. Set it with `builder.attribute(GraphWalker.MAX_ITERATIONS) { n }`. In `ToolCallLoop` the first model call is 1 node and each further call 2 (execute tool, send result), so N model calls take `2N - 1` nodes. A tool that answers "budget used up" is advice the model may ignore, so set the limit rather than writing your own call cap. **Verified** (0.8.0 source and `AgentWebResearchTest`).
- A tool loop's final answer is prose. Collect what the next step needs (sources, ids) inside the `@Tool` object, one instance per run, thread-safe because the loop may run tool calls in parallel. **Verified.**
- Run a tool loop on an uncached model (`useCache = false`). `CachingChatModel` never caches a tool-call response, so a replay returns only the final answer and the tools never run. **Documented** (cache key and tool-call rule in `CachingChatModel`).
- Spring AI turns a tool's exception into a text result for the model. Catch failures in the tool and return a short instruction; rethrow only an interrupt. **Documented.**

- A validate-and-retry loop is a graph: `write -> validate`, then `transformingEdge(validate, end, ok)`, `transformingEdge(validate, write, attempt < max) { correction }`, and a fallback edge to a node that throws. Carry the attempt number in the node types. `ctx.call(UserMessage(text))` appends the message and the reply to the conversation, so a correction automatically follows the rejected answer. **Verified** (`AgentScriptGeneratorTest`).
- A model node's `ctx.call()` returns only the `AssistantMessage`. Collect the `ChatResponse`s in the `ModelAccessor` when the step needs usage or reported cost per call. **Verified.**
- Without `instructions(...)` the agent sends no system message, so a first call of `[UserMessage(prompt)]` with the same options has the same LLM cache key as the regular `ChatClient` call. **Verified** (prompt asserted in the test).
- A node's exception reaches the caller as `RunException`. Rethrow its cause so the caller sees the stage's own failure message. **Verified.**

## Scoring and dedup stay off the agent

Scoring and dedup parse JSON through `RetryingJsonAnswerCaller`, not an agent. The agent caller retries an unparseable answer but not a provider error, and those stages need both. Research (`AgentWebResearch`, a `ChatClient` tool loop limited by `GraphWalker.MAX_ITERATIONS`) and compose (`AgentScriptGenerator`) are the only implementations of their steps. **Verified.**

## Jackson

- A Kotlin Boolean property named `isFoo` serializes as `foo` and cannot be read back, so a checkpoint holding one fails on resume. Annotate the getter and the constructor parameter with `@JsonProperty("isFoo")`, as `PastEpisodeMatch` does. A test reads back every node output type through `SqliteCheckpointStore`. **Verified** (the spike hit this with `PastEpisodeMatch.isFocusEpisode`).
- Do not disable `FAIL_ON_NULL_FOR_PRIMITIVES` on the checkpoint mapper: a missing primitive field must fail the read instead of becoming `false` or `0` in a resumed run. **Documented** (Jackson 3 default; no test here sets or asserts it).
