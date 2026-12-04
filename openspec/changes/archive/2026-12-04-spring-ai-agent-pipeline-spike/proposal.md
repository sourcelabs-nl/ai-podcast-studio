# Proposal

## Why

Spring AI Agent 0.8.0 (`org.springframework.experimental.ai:spring-ai-agent`, on Maven Central) is built on Spring AI 2.1.0, Spring Boot 4.2.0 and Jackson 3, which we run. It offers typed graph agents, checkpoint and resume, human-in-the-loop interrupts and tool-calling model graphs. We want to measure, against our current code, whether it simplifies orchestration, improves resume after failures, and whether agent-shaped steps change output quality or cost. The API is experimental. The spike therefore runs next to the existing pipeline, for sandbox runs only. `PipelineRunner` stays the default and a graph run publishes nothing.

## What Changes

- Add the `spring-ai-agent` and `spring-ai-agent-checkpoint` 0.8.0 dependencies, plus `spring-ai-agent-test` in test scope.
- Add a `SqliteCheckpointStore` backed by a new table (Flyway migration V89), keyed by session id and run id, with a JSON column and `updated_at`.
- Add an `EpisodeGraphAgent` that runs the existing stages as graph nodes: aggregate, cost gate, score, eligibility, dedup, research, compose, finalize.
- Add a review interrupt: a graph run that needs review pauses after compose and resumes on approval without recomposing.
- Add an `orchestrator: graph` flag on runs. Only sandbox runs accept it. Other runs reject it.
- Later phases swap single stages for agent-shaped steps: research as a tool-calling model graph, compose with a validation loop, score, dedup and recap as typed chat client agents.
- Measure each stage of the spike against the runner and record the results in `knowledge/`.

Out of scope: replacing `PipelineRunner` as the default, A2A, `SessionFeature` and chat memory, publishing from graph runs.

## Capabilities

### New Capabilities
- `agent-pipeline`: graph-orchestrated episode runs for sandbox use, with checkpoint resume, review interrupt, run selection and cost attribution.

### Modified Capabilities

## Impact

- `pom.xml` (new dependencies), a new Flyway migration (V89), new classes for the checkpoint store, the graph agent, a per-user `ModelAccessor` and run selection.
- Run request handling gains the `orchestrator` flag. `PipelineRunner`, `LlmPipeline` and the services stay unchanged and the graph nodes call them.
- Tests for the store, the graph, the review interrupt and the flag rejection.
- New entries in `knowledge/` with the measurements.
