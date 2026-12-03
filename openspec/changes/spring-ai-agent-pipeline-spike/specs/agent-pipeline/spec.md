# Spec Delta

## Purpose
Defines graph-orchestrated episode runs built on Spring AI Agent. They run only as sandbox runs, resume from checkpoints, pause for review and record all LLM calls.

## ADDED Requirements

### Requirement: Graph orchestrator is limited to sandbox runs
A run request MAY carry `orchestrator: graph`. The system SHALL accept the flag for sandbox runs and run the episode through the graph agent. The system SHALL reject the flag for every other run. When the flag is absent the system SHALL use `PipelineRunner`. A graph run SHALL NOT publish an episode.

#### Scenario: Sandbox run uses the graph
- **WHEN** a sandbox run is requested with `orchestrator: graph`
- **THEN** the episode runs through the graph agent and no `PipelineRunner` stage runs

#### Scenario: Non-sandbox run rejects the flag
- **WHEN** a non-sandbox run is requested with `orchestrator: graph`
- **THEN** the system rejects the request with a validation error and starts no run

#### Scenario: Default orchestrator
- **WHEN** a run is requested without the `orchestrator` flag
- **THEN** `PipelineRunner` runs the episode as before

#### Scenario: Graph run does not publish
- **WHEN** a graph run completes
- **THEN** the episode is not published to any target

### Requirement: Graph run resumes after a crash
The system SHALL save a checkpoint after each completed stage of a graph run in the `agent_checkpoint` table, keyed by session id and run id. A graph run interrupted by a crash SHALL resume after the last completed stage. It SHALL NOT repeat completed stages. The system SHALL delete the checkpoint when the run succeeds. Node outputs SHALL carry ids and small value types, not entities.

#### Scenario: Resume after crash during compose
- **WHEN** the process stops while compose runs and the run is resumed
- **THEN** aggregate, cost gate, score, eligibility, dedup and research do not run again and compose runs again

#### Scenario: Checkpoint removed on success
- **WHEN** a graph run completes
- **THEN** no checkpoint row remains for its run id

#### Scenario: Checkpoint store round trip
- **WHEN** a checkpoint is saved, read back, then deleted
- **THEN** the read returns the same state as saved and the read after the delete returns nothing

### Requirement: Cost gate ends a graph run
The graph agent SHALL apply the cost gate after aggregation. When the estimated cost is over budget the run SHALL end without running the later stages.

#### Scenario: Over budget
- **WHEN** the estimated pipeline cost exceeds the budget
- **THEN** the run ends after the cost gate and no score, compose or finalize node runs

### Requirement: Graph run pauses for review
When the podcast requires review, a graph run SHALL pause with an interrupt after finalize, with the episode at `PENDING_REVIEW` and its recap generated. The reviewer's decision SHALL resume the run: an approved episode ends `GENERATED` and a rejected one `DISCARDED`. Resuming SHALL NOT run any stage before the pause again. A graph run never generates audio, so the regular review flow SHALL reject an experiment episode.

#### Scenario: Pause for review
- **WHEN** a graph run finishes compose and the podcast requires review
- **THEN** the run pauses, the episode is pending review and no audio is generated

#### Scenario: Approval resumes without recomposing
- **WHEN** a paused run is approved, even after the agent is rebuilt
- **THEN** the episode ends generated and compose does not run again

#### Scenario: Rejection discards the episode
- **WHEN** a paused run is rejected
- **THEN** the episode is discarded

#### Scenario: Regular review flow rejects an experiment episode
- **WHEN** the approve or script-edit endpoint is called for an experiment episode
- **THEN** the request is rejected and no audio is generated

#### Scenario: A run resumed past the pause returns to review
- **WHEN** a run fails after the pause and is resumed
- **THEN** it reaches the pause again and the episode is pending review

### Requirement: Graph run records every LLM call
Every LLM call in a graph run SHALL be recorded in `llm_call` with the episode attribution, and the provider-reported cost SHALL be kept. This SHALL hold for calls made by agent-shaped steps, including calls made inside a tool-calling loop.

#### Scenario: Stage calls are attributed
- **WHEN** a graph run completes
- **THEN** each LLM call of the run has an `llm_call` row with the episode id

#### Scenario: Agent step calls are attributed
- **WHEN** the research step runs as a tool-calling model graph and the model calls the search tool twice
- **THEN** every model call of that step has an `llm_call` row with the episode id
