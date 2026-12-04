# agent-pipeline Specification

## Purpose
Defines the agent-shaped steps of an episode run: LLM call recording, the research tool-calling agent and the compose validation loop.

## Requirements

### Requirement: Every run records every LLM call
Every LLM call in an episode run SHALL be recorded in `llm_call` with the episode attribution, and the provider-reported cost SHALL be kept. This SHALL hold for calls made by agent-shaped steps, including calls made inside a tool-calling loop.

#### Scenario: Stage calls are attributed
- **WHEN** a run completes
- **THEN** each LLM call of the run has an `llm_call` row with the episode id

#### Scenario: Agent step calls are attributed
- **WHEN** the research step runs as a tool-calling model graph and the model calls the search tool twice
- **THEN** every model call of that step has an `llm_call` row with the episode id

### Requirement: Research runs as a tool-calling agent
A run with web research enabled SHALL gather its sources with a tool-calling model agent that chooses and refines its own search queries. The agent SHALL issue at most the episode's query cap of searches and at most the query cap plus 2 model calls. Every source the search tool returned SHALL be recorded against the episode and passed to compose. A failed agent run SHALL keep the sources found before it failed and SHALL NOT fail the episode.

#### Scenario: Agent sources reach compose
- **WHEN** the research agent calls the search tool and then answers
- **THEN** every source the tool returned is recorded against the episode and passed to compose

#### Scenario: Model ignores the budget
- **WHEN** the model keeps calling the search tool after the query cap is spent
- **THEN** no search runs past the cap and the run stops after the query cap plus 2 model calls

#### Scenario: Run cancelled during research
- **WHEN** the run is cancelled while a search is in flight
- **THEN** the search is interrupted, the run ends as cancelled and the episode is not marked failed

### Requirement: Compose runs as a validation loop
Compose SHALL produce a speaker-tagged script with a model graph that writes the script, validates its speaker tags with the stage's role-tag checks, and on a problem sends the correction after the rejected script and writes again. It SHALL make at most three attempts and then fail with a compose error. The usage of every attempt SHALL count toward the episode. The first attempt SHALL send the compose prompt with the stage's configured options.

#### Scenario: Untagged script is corrected
- **WHEN** the first script has no speaker tags and the second is valid
- **THEN** the second call carries the rejected script and the correction, and the valid script is returned with the usage of both calls

#### Scenario: Script stays invalid
- **WHEN** three scripts in a row fail validation
- **THEN** the compose fails with "Compose LLM repeatedly ..." after 3 attempts
