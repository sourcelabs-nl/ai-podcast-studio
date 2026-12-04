---
name: spring-ai-agent
description: Rules and verified behaviour of Spring AI Agent (org.springframework.experimental.ai, graph agents, checkpoints, interrupts, ModelGraphAgent, ChatClientAgent) in this project. Consult BEFORE writing or changing code that uses graphAgent, modelGraphAgent, ChatClientAgent, CheckpointFeature, CheckpointStore or interrupt, and when reviewing files under com.aisummarypodcast.agent.
---

# Spring AI Agent

Experimental library, version 0.8.0, built on Spring AI 2.1.0, Spring Boot 4.2.0 and Jackson 3. Planned to merge into Spring AI 3.0 (May 2027). The API can change between 0.x releases: keep its use behind our own classes in `com.aisummarypodcast.agent`.

Each rule below says how it was established: **verified** (a test in this repository asserts it), or **documented** (read in the library's README, DESIGN.md or sources, not yet tested here).

## Setup

- Artifacts on Maven Central, groupId `org.springframework.experimental.ai`: `spring-ai-agent` (core, graph agents, Kotlin DSL), `spring-ai-agent-checkpoint`, `spring-ai-agent-test` (test scope, `ScriptedChatModel`). Version in the `spring-ai-agent.version` property. **Verified** (resolves, brings Jackson 3 only).
- There is no Spring Boot starter and no auto-configuration. The library creates no beans: build agents yourself. **Documented.**
- Kotlin DSL entry points live in `org.springframework.ai.agent.graph`: `graphAgent<I, O> { }` (no model) and `modelGraphAgent<I, O>(chatModel or modelAccessor) { }`. **Verified** (`graphAgent`).

## Graphs

- `node<I, O>(name) { input -> output }` runs arbitrary Kotlin. Capture services in the lambda. Chain with `start then a then b then end`. **Verified.**
- Conditional edges are tested in the order they were added, so put the conditional exit before the plain edge: `transformingEdge(select, stop, { it.ids.isEmpty() }) { it.episodeId }` then `edge(select, next)`. **Verified** (`EpisodeGraphAgentFactoryTest`, nothing-to-compose paths).
- Edge conditions and transformers must be pure, because resume replays them. **Documented.**
- Graph nodes are synchronous. Call our `suspend` stages with `runBlocking` inside the node, and run the agent itself inside `withContext(Dispatchers.IO)`, so the blocking happens on an I/O thread. **Verified.**
- Per-run values that never change (podcast, window, run configuration) are captured by the node lambdas through a context object, so they never land in a checkpoint. On resume, rebuild that context from the episode and build a fresh agent. **Verified** (`EpisodeGraphRunnerTest`).
- Ids passed between nodes lose their order when reloaded with `findAllById`. Re-sort by the id list (`EpisodeGraphAgentFactory.loadInOrder`). **Verified.**
- Cycles are allowed up to 100 iterations per agent. Fork/join edges are not supported: use `parallel(...)`. **Documented.**
- Do not use `AgentNodes.parallel` / `parallel(...)` where tracing or logging context matters: it does not propagate ThreadLocals. A parallel node is also atomic for checkpoints: it re-runs as a whole. **Documented.**

## Checkpoints and resume

- Persist checkpoints with `SqliteCheckpointStore` (table `agent_checkpoint`, one row per run). Never use the library's `InMemoryCheckpointStore` or `FileCheckpointStore` in the application: they do not fit the database-backed, restart-safe model. **Verified** (`SqliteCheckpointStoreTest`).
- Enable `CheckpointFeature(store)` on the top-level agent only; a subagent with its own CheckpointFeature fails. **Documented.**
- A snapshot is saved after every completed node and deleted when the run succeeds. A failed run keeps it. **Verified.**
- Resume a failed run by calling `agent.result(input, sameRunIdentification)` on a freshly built agent. It continues after the last completed node; completed nodes do not run again. **Verified.**
- The step that was running when the run failed runs again on resume. Every node must be idempotent. **Verified** (the failing node runs twice).
- A checkpoint is saved after each node, never inside one. Everything a node does runs again when the run resumes in it, so give expensive or paid work its own node: in `EpisodeGraphAgentFactory`, `research` is a node before `compose`, and a crash during compose resumes without researching again. A node's output lands in the checkpoint, so keep it a plain data class that Jackson can serialize. **Verified** (crash test: `kill -9` during compose, `POST /graph-runs/{id}/resume`).
- After a crash, startup sets a `GENERATING` graph-run episode to `FAILED`, and `POST /graph-runs/{id}/resume` continues after the last completed node. A failed run needs no clean-up first. **Verified** (crash test, episode 346).
- A failed run surfaces as `RunException`, which carries the `RunIdentification` (`getRunId()`) and the node's exception as its cause. **Verified.**
- A `CancellationException` from a node also arrives wrapped in `RunException`. Rethrow the cause instead of failing the episode: the run did not fail, and its checkpoint lets it resume. **Verified** (`EpisodeGraphRunnerTest`).
- Identify a run by its episode (`RunIdentification("episode-graph", "episode-<id>")`), so resuming needs no extra stored run id. **Verified.**
- Node outputs are stored in the snapshot as JSON through the injected Spring `JsonMapper`, so they must be Jackson-serializable. Kotlin data classes round-trip. Pass ids and small values between nodes, never entities: the data already lives in the database and snapshots stay small. **Verified** (data class round trip).

## Human in the loop

- `interrupt<T, R>(name) { payload }` pauses the run. A synchronous `result()` throws `InteractionRequiredException` directly, not wrapped in `RunException`; its `payload` is what the lambda returned. Catch it before `RunException` and report the run as paused, never as failed. **Verified** (`EpisodeGraphAgentFactoryTest`, `EpisodeGraphRunnerTest`).
- Resume with `agent.resumeResult(runIdentification, answer)` on a freshly built agent. The answer, of type `R`, becomes the interrupt node's output. Nodes before the pause do not run again. **Verified.**
- A paused run keeps its checkpoint in SQLite and survives a restart; the checkpoint is removed when the resumed run completes. **Verified** (`SqliteCheckpointStoreTest`).
- The interrupt's output type is the answer, so the value that went into the interrupt is gone afterwards. Read what the next nodes need from the database or from the captured run context, not from the interrupt. **Verified** (`record-review` reads the episode id from the context).
- An interrupt cannot be the first node: resume needs a checkpoint from at least one completed node. **Documented.**
- Keep the episode status and the run state in step. The node before the interrupt sets `PENDING_REVIEW`, the review path accepts only that status, and the runner sets `PENDING_REVIEW` again on every pause: a run resumed after a failure past the pause reaches the interrupt again with the episode reset to `GENERATING`. **Verified** (`EpisodeGraphRunnerTest`).
- A graph episode parked at a status the regular flow also uses is exposed to the regular endpoints. `PENDING_REVIEW` let the review API approve a sandbox episode into TTS; guard those endpoints on the episode's purpose. **Verified** (`EpisodeServiceTest`, experiment rejection).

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

- A `ModelCallInterceptor` sees each model call and can call `jp.proceed` again with a changed `Prompt`, so a parse-and-retry loop fits in it: parse inside, keep the parsed value on the interceptor (one instance per call), retry with the corrected user message. The parse that `ChatClientAgent` itself runs comes after the interceptor, so the stage's own parser must run inside it. **Verified** (`AgentJsonAnswerCallerTest`).
- `ChatClientAgent.builder(chatClient).interceptor(...)` takes its options from the client's defaults: pass `chatClient.mutate().defaultOptions(options).build()`. **Verified.**
- `ChatClient.responseEntity(converter)` appends `System.lineSeparator()` plus the converter's format to the user message (`ChatModelCallAdvisor`, spring-ai-client-chat 2.1.0). A path that calls `.chatResponse()` and converts by hand must append the same text, or the prompt and its cache key change. **Verified** (source, and `ArticleScoreSummarizerTest`).
- Two beans of one interface (the regular implementation and the agent one) need `@Primary` on the regular one, or the context fails to start. Unit tests that build classes by hand do not catch it; `contextLoads` does. **Verified.**

## Cancellation

- Agent runs block their thread. `withContext(Dispatchers.IO)` around `result()` never interrupts it, and `runBlocking` inside a node starts a Job that is not a child of the caller. Run the agent in `runInterruptible(Dispatchers.IO)`: cancelling the coroutine interrupts the thread, the node's `runBlocking` cancels its body, and the interrupt arrives wrapped in `RunException`. **Verified** (`EpisodeGraphRunnerTest`, `AgentWebResearchTest`).
- Recognise a cancelled caller by walking the cause chain for `InterruptedException`, `InterruptedIOException` (HTTP clients wrap the interrupt) or `CancellationException` (`agent/Interrupts.kt`). **Verified.**
