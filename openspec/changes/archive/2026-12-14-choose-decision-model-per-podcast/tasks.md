## 1. Registry and defaults

- [x] 1.1 Add `DECISION` to `ModelType` and the four decision models to `application.yaml` with OpenRouter prices
- [x] 1.2 Set the gate default to `liquid/d1.3-ultra` in `application.yaml` and `DedupGateProperties`
- [x] 1.3 Add `deepseek/deepseek-v4.1-flash-1214` and `z-ai/glm-5.4`, remove the superseded DeepSeek and GLM entries, move the stage defaults to 1214

## 2. Per-podcast gate model

- [x] 2.1 `LlmModelOverrides.GATE_MODEL_KEY` and `gateModel()`
- [x] 2.2 `CoveredTopicGate.evaluate` and `TopicDedupFilter.filter` take the podcast's gate model, falling back to the configured one
- [x] 2.3 `PodcastValidator` rejects a gate model that is not a selectable decision model
- [x] 2.4 `/config/defaults` returns `llmModels.gate`
- [x] 2.5 The costs view reads the gate model from the episode's `dedup-gate` requests

## 3. Frontend

- [x] 3.1 Rename the LLM tab to Models and add the Decision Model select with reset

## 4. Tests

- [x] 4.1 `CoveredTopicGateTest`: the podcast's model is asked, the configured one is the fallback
- [x] 4.2 `PodcastValidatorTest`: decision model accepted, chat, unknown and unselectable models rejected
- [x] 4.3 `LlmCallGateModelTest`: the gate model is read from the episode's own requests
