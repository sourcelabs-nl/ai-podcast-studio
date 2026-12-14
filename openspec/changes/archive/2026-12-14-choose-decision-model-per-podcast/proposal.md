## Why

The already-covered gate ran on one decision model, `typesafe/jev-1.13`, fixed in `application.yaml` and invisible in the UI. Measured on 20 planted repeats and 23 fresh candidates, Liquid `d1.3-ultra` caught 18 repeats against Jev's 12 to 13, excluded no fresh candidate, and cost the same per request (`knowledge/models-and-apis/decision-models-on-the-covered-gate.md`). The chat-model registry also carried six superseded DeepSeek and GLM entries.

## What Changes

- The model registry gains a third type, `decision`, with four OpenRouter decision models: `liquid/d1.3-ultra`, `typesafe/jev-1.13`, `baseten/mammoth-1`, `perplexity/pplx-decider-v1.3:free`. Prices are from OpenRouter's decisions listing.
- The gate's configured default becomes `liquid/d1.3-ultra`.
- A podcast can choose its gate model under the `gate` key of its existing `llmModels` overrides. The gate uses that model, else the configured default. A gate model that is not a selectable decision model is rejected with 400.
- `GET /config/defaults` returns the gate default under `llmModels.gate`. Decision models appear in `availableModels` with type `decision`.
- The episode costs view names the gate model the episode's own gate requests used, instead of the current configured default.
- The settings tab "LLM" is renamed "Models" and gains a Decision Model select with a reset to the system default.
- The registry adds `deepseek/deepseek-v4.1-flash-1214` and `z-ai/glm-5.4`, and every stage default moves to `deepseek/deepseek-v4.1-flash-1214`. The older DeepSeek v4/v4.1 and GLM 5.2/5.3 entries are removed.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `article-dedup-filter`: the gate model is chosen per podcast.
- `model-registry`: a `decision` model type.
- `frontend-podcast-settings`: a Models tab with the decision model.

## Impact

- Code: `ModelType`, `LlmModelOverrides`, `PodcastValidator`, `CoveredTopicGate`, `TopicDedupFilter`, `LlmPipeline`, `ConfigController`, `EpisodeController`, `EpisodeService`, `LlmCallRepository`, `application.yaml`, the settings page.
- No schema change: the gate model is stored in the existing `llm_models` JSON.
- Episodes generated on a removed chat model that carry no provider-reported cost lose their configured-rate fallback.
