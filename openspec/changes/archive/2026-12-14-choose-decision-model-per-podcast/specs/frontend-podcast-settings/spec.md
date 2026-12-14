# Spec Delta

## ADDED Requirements

### Requirement: Models tab with the decision model

The settings page SHALL name its model tab "Models". Below the filter, dedup and compose model rows it SHALL show a Decision Model select listing the `openrouter` models of type `decision`, showing the system default when the podcast sets none, and offering a reset that removes the podcast's `gate` override.

#### Scenario: Default shown
- **WHEN** the podcast has no `gate` override
- **THEN** the select shows the `llmModels.gate` default with "Using system default"

#### Scenario: Override and reset
- **WHEN** the user picks a decision model and later presses Reset
- **THEN** `llmModels.gate` is set to that model, and Reset removes it
