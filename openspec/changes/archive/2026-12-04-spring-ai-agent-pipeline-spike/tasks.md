# Tasks

## 1. Foundation

- [x] 1.1 Add `spring-ai-agent` and `spring-ai-agent-checkpoint` 0.8.0 to `pom.xml`, and `spring-ai-agent-test` in test scope. Verify the build compiles on Spring AI 2.1.0.
- [x] 1.2 Add Flyway migration V89 creating `agent_checkpoint` (session id, run id, JSON state, `updated_at`, unique key on session id and run id).
- [x] 1.3 Implement `SqliteCheckpointStore` (`save`, `getLatestSnapshot`, `delete`) with the Spring `JsonMapper`.
- [x] 1.4 Test save, get and delete, and the JSON round trip of a `ResumeState`.

## 2. Orchestration graph

- [x] 2.1 Define the node input and output value types (ids and small values, Jackson-serializable).
- [x] 2.2 Implement `EpisodeGraphAgentFactory` with nodes select (aggregate, cost gate, score and eligibility, as `LlmPipeline.aggregateScoreAndFilter` offers them), dedup, compose (with research) and finalize, each calling the existing service, and `EpisodeGraphRunner` to start and resume a sandbox run.
- [x] 2.3 Add the conditional edges to a nothing-to-compose node when selection (including a tripped cost gate) or dedup leaves nothing.
- [x] 2.5 Keep scoring concurrency inside the select node. Do not use `AgentNodes.parallel`.
- [x] 2.6 Test the happy path, both nothing-to-compose exits, resume after a compose failure, article order, and the runner's start, resume rejections, failure and cancellation handling, with mocks.

## 3. Review as interrupt

- [x] 3.1 Add an interrupt after finalize when the podcast requires review, with the episode at `PENDING_REVIEW`.
- [x] 3.2 Resume with `resumeResult` on the reviewer's decision: approved ends `GENERATED`, rejected ends `DISCARDED`. No audio, since a graph run is a sandbox run.
- [x] 3.3 Test: pause, rebuild the agent, resume, and assert compose does not run again; the pause also survives in the SQLite store.
- [x] 3.4 Reject experiment episodes in the regular approve and script-edit flow, and return a run resumed past the pause to `PENDING_REVIEW`.

## 4. Run selection

- [x] 4.1 Add `EpisodeGraphController` with start, resume and review endpoints (202, background run in `EpisodeGraphRunner`'s own scope).
- [x] 4.2 Make every graph run a sandbox run by construction, and accept resume and review only for an experiment episode with a graph checkpoint (409 otherwise, via `PodcastExceptionHandler`).
- [x] 4.3 Test the endpoints (202, 404 for a foreign podcast or episode, 409 for a wrong episode) and the runner's guards.

## 5. Measure orchestration

- [x] 5.0 Check that every LLM call of the graph run has an `llm_call` row with the episode id.
- [x] 5.1 Run the same window twice in the sandbox (runner, then graph). Compare `llm_call` cost, duration, script and lines of orchestration code.
- [x] 5.2 Crash test: kill the process during compose, resume, and count the repeated work.
- [x] 5.3 Record the results in `knowledge/` with `/kb-add`.

## 6. Research as a model graph

- [x] 6.0 Expose the recording model through `ChatClientFactory.createChatModel`, with the episode attribution fixed per run, and give the agent its default options through `RecordingModelAccessor`.
- [x] 6.1 Implement the research step as a `modelGraphAgent` with Tavily as a tool in a `ToolCallLoop`, so the model chooses and refines queries.
- [x] 6.2 Add a call budget for the loop: the tool caps searches, the agent's `GraphWalker.MAX_ITERATIONS` limits model calls to the query cap plus 2.
- [x] 6.3 Test the budget stop, the `llm_call` attribution of every loop call, and cancellation of a run in flight.
- [x] 6.4 Live run of the research agent on a window with unprocessed articles; compare sources, searches, cost and duration with the planned research.

## 7. Compose as a model graph

- [x] 7.1 Implement compose as a `modelGraphAgent`: compose node, validation node, and an edge back to compose on a speaker-tag failure, replacing `RoleTagValidationAdvisor` in the graph variant.
- [x] 7.2 Cap the validation loop: two corrections after the first attempt, shared with the advisor through `MAX_RETRIES`.
- [x] 7.3 Decided against the optional tools: compose already receives the history and research in its prompt, and a tool round would bring back the second compose round the pre-compose research removed.
- [x] 7.4 Test the loop back on a speaker-tag failure and the cap.
- [x] 7.5 Live run of the compose agent; compare script, attempts, cost and duration with the regular compose.

## 8. Score, dedup and recap as typed agents

- [x] 8.1 Implement score and dedup as a `ChatClientAgent` behind the `JsonAnswerCaller` seam; each stage keeps its own parser (dedup salvages truncated answers), so both paths parse identically. Recap is not converted: one free-text call with no retry, where an agent adds nothing.
- [x] 8.2 Replace the prompt-mutating retry with a `ModelCallInterceptor` that still avoids a `CachingChatModel` replay.
- [x] 8.3 Test the retry without a cache replay, prompt equivalence with the regular caller, and the format instructions.
- [x] 8.4 Superseded by `graph-production-pipeline`, which removed the sandbox seams. (If the graph orchestrator is adopted: group the sandbox seams (`webResearch`, `scriptGenerator`, `jsonAnswerCaller`) into one object instead of a parameter each, and share the article-set recompose setup and source-episode guards with `PipelineRunner`/`ExperimentService`.)

## 9. Measure steps

- [x] 9.1 Run the graph with agent steps and the runner on the same window. Compare the `ScriptJudge` score, research sources, and cost and duration per stage.
- [x] 9.0 Let a graph run recompose an existing episode's article set as an experiment episode of it, so it compares with regular experiment runs on the same articles.
- [x] 9.2 Record the results in `knowledge/` with `/kb-add`.
