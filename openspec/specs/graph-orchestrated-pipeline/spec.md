# graph-orchestrated-pipeline Specification

## Purpose
Defines how every episode run executes as one checkpointed Spring AI Agent graph behind `PipelineRunner`, and how a retry resumes it.

## Requirements


### Requirement: Checkpoint lifecycle
A run that is not a retry SHALL delete any stale checkpoint for its run id before it starts. The run id SHALL be session `episode-pipeline`, key `episode-<id>`. The checkpoint SHALL be deleted when the run succeeds. When a run fails, the checkpoint SHALL be kept only for window or focus input with the Deliver outcome, and SHALL be dropped for article-set input, the Review and Sandbox outcomes, and a nothing-to-compose failure on a retry. The episode SHALL be marked failed before the checkpoint is deleted. Deleting an episode SHALL remove its checkpoint.

#### Scenario: Fresh run discards a stale checkpoint
- **WHEN** a run that is not a retry starts for an episode that still has a checkpoint
- **THEN** the checkpoint is deleted and the run starts at the first step

#### Scenario: Failed deliver run keeps its checkpoint
- **WHEN** a window run with the Deliver outcome fails
- **THEN** the episode is FAILED and its checkpoint remains

#### Scenario: Failed sandbox run drops its checkpoint
- **WHEN** a Sandbox or Review run, or an article-set run, fails
- **THEN** the episode is FAILED and no checkpoint remains

#### Scenario: Deleted episode loses its checkpoint
- **WHEN** an episode is deleted
- **THEN** no checkpoint row remains for it once the deletion commits

### Requirement: Cancellation is not a failure
A run SHALL count as cancelled only when an `InterruptedException` or `CancellationException` is in the failure's cause chain or the calling coroutine is no longer active. A cancelled run SHALL NOT mark the episode failed. Any other failure, including a socket timeout, SHALL fail the episode.

#### Scenario: Timeout fails the episode
- **WHEN** a provider call ends in a socket timeout
- **THEN** the episode is FAILED

#### Scenario: Interrupt cancels the run
- **WHEN** the calling coroutine is cancelled while a step runs
- **THEN** the run ends as cancelled and the episode is not marked failed

### Requirement: Review is status-based
The graph SHALL contain no interrupt. A run that requires review SHALL end with the episode at `PENDING_REVIEW`, and the review API SHALL approve or discard it.

#### Scenario: Review run
- **WHEN** a run with the Review outcome completes
- **THEN** the episode is `PENDING_REVIEW` and the checkpoint is removed
