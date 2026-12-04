## ADDED Requirements

### Requirement: Every episode run executes as a checkpointed graph
`PipelineRunner` SHALL run every run that writes to an episode as a Spring AI Agent graph with a checkpoint store, using the episode id as the run id. Every completed step SHALL be checkpointed, so that an interrupted run can continue after its last completed step.

#### Scenario: Scheduled run
- **WHEN** a scheduled run starts for a window with eligible articles
- **THEN** the graph selects, dedups, researches, composes and delivers the episode, and the checkpoint is removed when the run completes

#### Scenario: Nothing to compose
- **WHEN** no article is eligible or every article is a duplicate
- **THEN** the placeholder episode is deleted and the result is NothingToCompose, except for a retry, which fails

### Requirement: Every run route is a graph route
The graph SHALL support window, focus and article-set input, and the Deliver, Review and Sandbox outcomes, with the same results as before this change. A preview SHALL run the selection and compose steps without writing an episode or a checkpoint.

#### Scenario: Focus run with reviewer feedback
- **WHEN** a focus episode under review is recomposed with feedback
- **THEN** the script is rewritten with the feedback and the episode stays at PENDING_REVIEW

#### Scenario: Experiment
- **WHEN** an experiment runs on an episode's article set
- **THEN** the result is stored as a sandbox episode that is never published

### Requirement: Retry resumes the checkpoint
A retry of a failed episode SHALL resume the episode's checkpoint when one exists, without repeating a completed step. Without a checkpoint it SHALL start at the step the episode's persisted state allows: finalize when a script exists, compose when articles are linked, otherwise the full run.

#### Scenario: Crash during compose
- **WHEN** the application stops during compose and the episode is retried
- **THEN** selection, dedup and research do not run again, and compose runs once more

#### Scenario: Failure after the graph
- **WHEN** an episode failed in TTS and is retried
- **THEN** only the finalize step runs

### Requirement: Agent steps are the only implementation
Research SHALL run as a tool-calling agent and compose SHALL validate speaker tags in a graph loop. Scoring and dedup SHALL parse their JSON answers through a call that retries both an unparseable answer and a provider error. No second implementation of these steps SHALL remain.

#### Scenario: Untagged script
- **WHEN** compose returns a script without speaker tags
- **THEN** the compose loop sends the correction and accepts a tagged script, at most 3 attempts

### Requirement: Progress events keep their stage names
The graph steps SHALL emit the stage progress events the dashboard consumes, with the stage names used before this change.

#### Scenario: Dashboard progress
- **WHEN** a manual run passes dedup and compose
- **THEN** the dashboard receives the `dedup_saved` and `script_saved` stage events
