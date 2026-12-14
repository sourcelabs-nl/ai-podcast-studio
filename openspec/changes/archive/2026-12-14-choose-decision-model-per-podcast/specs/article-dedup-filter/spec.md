# Spec Delta

## ADDED Requirements

### Requirement: The gate runs on the podcast's chosen decision model

The already-covered gate SHALL call the decision model stored under the `gate` key of the podcast's `llmModels` overrides, and SHALL fall back to `app.llm.dedup.gate.model` (default `liquid/d1.3-ultra`) when the podcast sets none. Saving a podcast whose gate model is not a configured, selectable model of type `decision` SHALL fail with 400. The episode costs view SHALL name the model the episode's own `dedup-gate` requests used.

#### Scenario: A podcast override is used
- **WHEN** a podcast's `llmModels.gate` is `openrouter` / `baseten/mammoth-1`
- **THEN** the gate's requests name `baseten/mammoth-1`

#### Scenario: No override falls back to the configured model
- **WHEN** a podcast has no `gate` entry
- **THEN** the gate's requests name `app.llm.dedup.gate.model`

#### Scenario: A chat model is rejected as gate model
- **WHEN** a podcast is saved with `llmModels.gate` naming a model of type `llm`
- **THEN** the request fails with 400 and nothing is saved

#### Scenario: The costs view names the model that ran
- **WHEN** an episode's `dedup-gate` requests ran on `liquid/d1.3-ultra`
- **THEN** its costs view names `liquid/d1.3-ultra`, whatever the configured default is now
