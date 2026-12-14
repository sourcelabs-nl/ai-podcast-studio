# Spec Delta

## ADDED Requirements

### Requirement: The registry holds decision models

A model entry SHALL accept `type: decision` for a model served on OpenRouter's decisions endpoint. Decision models SHALL appear in `GET /config/defaults` `availableModels` with type `decision`, and `llmModels.gate` SHALL carry the configured gate default.

#### Scenario: Decision models are listed
- **WHEN** the registry holds `liquid/d1.3-ultra` with `type: decision`
- **THEN** `/config/defaults` lists it under `openrouter` with type `decision`
