# Capability: Model Registry

## Purpose

Named model definitions in application configuration with provider and model ID, plus global stage-to-model default mappings for the LLM pipeline.

## Requirements

### Requirement: Named model definitions in application configuration
The system SHALL support defining models in `application.yaml` under `app.models`, organized as a two-level nested map: `app.models.<provider>.<model-name>`. Each model entry SHALL have a `type` field with value `llm` or `tts`. LLM models MAY have `input-cost-per-mtok` and `output-cost-per-mtok` fields (USD per million tokens). TTS models MAY have a `cost-per-million-chars` field (USD per million characters). Each entry MAY have a `selectable` field (boolean, default `true`). The models SHALL be loaded into `AppProperties` at startup as a `Map<String, Map<String, ModelCost>>` (provider to model name to cost definition).

An entry marked `selectable: false` SHALL remain fully usable for cost resolution while being withheld from the models offered for per-podcast selection. A registry entry is the only means by which a past episode's cost is resolved (`ModelResolver` yields `cost = null` when a model is absent), so an entry SHALL NOT be deleted merely because the model can no longer serve a request. A model SHALL be marked unselectable when every one of its endpoints is rejected by the routing quantization floor, which is the case for every vendor-native model: OpenAI, Anthropic and Google report their endpoints' quantization as `unknown`, so such a model answers any request with `404 No endpoints found` and offering it for selection can only produce a generation that cannot succeed.

The `app.models.inworld` registry SHALL include the following TTS entries: `inworld-tts-1.5-max`, `inworld-tts-1.5-mini`, and `inworld-tts-2`.

The `app.models.openrouter` registry SHALL include the Anthropic Claude 5 generation as LLM entries: `anthropic/claude-sonnet-5` (input 2.00, output 10.00 USD per Mtok) and `anthropic/claude-opus-5` (input 5.00, output 25.00 USD per Mtok), alongside the Claude 4.x entries. All of these SHALL be marked `selectable: false`, as SHALL `openai/gpt-5.4-nano`.

Pricing values for every registry entry SHALL be taken from the provider's published rates rather than estimated, and for an OpenRouter model SHALL be the cheapest endpoint that clears the routing quantization floor, since that is the price routing can actually select. The model-level rate quoted in a catalogue listing is not sufficient on its own, because it may belong to an endpoint the floor excludes.

The `app.models.openrouter` registry SHALL include the Z.ai GLM entries `z-ai/glm-5.2` (input 0.42, output 1.32 USD per Mtok) and `z-ai/glm-5.3` (input 1.12, output 3.52 USD per Mtok).

A registry key MAY be a provider routing alias rather than a pinned model release, in which case the key SHALL be the exact slug the provider's API accepts (including any prefix such as OpenRouter's leading `~`) and its configured pricing SHALL be treated as approximate, since the alias resolves to whichever release is current. The `app.models.openrouter` registry SHALL include the alias `~deepseek/deepseek-v4-flash-latest` (input 0.05, output 0.16 USD per Mtok) alongside the pinned `deepseek/deepseek-v4-flash` entry. Because an alias's target moves without notice, and a new target can carry different reasoning defaults, a pinned release SHALL be preferred for a stage default.

#### Scenario: LLM models defined under provider
- **WHEN** `application.yaml` contains `app.models.openrouter` with entries `openai/gpt-5.4-nano` (type: llm, input-cost-per-mtok: 0.20) and `anthropic/claude-sonnet-4.6` (type: llm, input-cost-per-mtok: 3.00)
- **THEN** `AppProperties.models["openrouter"]` contains two `ModelCost` entries keyed by `openai/gpt-5.4-nano` and `anthropic/claude-sonnet-4.6`, both with type LLM

#### Scenario: Claude 5 models registered under OpenRouter
- **WHEN** the application starts with `app.models.openrouter` containing `anthropic/claude-sonnet-5` (type: llm, input-cost-per-mtok: 2.00, output-cost-per-mtok: 10.00) and `anthropic/claude-opus-5` (type: llm, input-cost-per-mtok: 5.00, output-cost-per-mtok: 25.00), both `selectable: false`
- **THEN** `AppProperties.models["openrouter"]` contains both entries with type LLM and those per-Mtok costs, alongside the existing Claude 4.x entries
- **AND** `GET /config/defaults` does NOT list them under `availableModels.openrouter`, because every Anthropic endpoint is rejected by the routing quantization floor, while their pricing still resolves for any episode generated on them

#### Scenario: GLM-5.3 registered under OpenRouter
- **WHEN** the application starts with `app.models.openrouter` containing `z-ai/glm-5.3` (type: llm, input-cost-per-mtok: 1.12, output-cost-per-mtok: 3.52)
- **THEN** `AppProperties.models["openrouter"]` contains the entry with type LLM and those per-Mtok costs, alongside the existing `z-ai/glm-5.2` entry
- **AND** `GET /config/defaults` lists `z-ai/glm-5.3` under `availableModels.openrouter` so it can be selected as a per-podcast stage override

#### Scenario: An unselectable model still resolves a cost
- **WHEN** a podcast overrides a stage to `anthropic/claude-opus-5`, which is marked `selectable: false`
- **THEN** `ModelResolver` resolves it to a `ResolvedModel` carrying that entry's pricing rather than a null cost

#### Scenario: Selectable defaults to true
- **WHEN** a registry entry omits `selectable`
- **THEN** it is treated as selectable and appears among the models offered for selection

#### Scenario: Routing alias registered under OpenRouter
- **WHEN** the application starts with `app.models.openrouter` containing `~deepseek/deepseek-v4-flash-latest` (type: llm, input-cost-per-mtok: 0.05, output-cost-per-mtok: 0.16)
- **THEN** `AppProperties.models["openrouter"]` contains an entry keyed by the full alias slug `~deepseek/deepseek-v4-flash-latest`, with the leading `~` preserved so the slug can be sent to the OpenRouter API unchanged
- **AND** the pinned `deepseek/deepseek-v4-flash` entry remains present as a separate entry with its own pricing

#### Scenario: TTS models defined under provider
- **WHEN** `application.yaml` contains `app.models.inworld` with entry `inworld-tts-1.5-max` (type: tts, cost-per-million-chars: 10.00)
- **THEN** `AppProperties.models["inworld"]` contains a `ModelCost` entry keyed by `inworld-tts-1.5-max` with type TTS

#### Scenario: Inworld TTS-2 model registered
- **WHEN** `application.yaml` contains `app.models.inworld` with entry `inworld-tts-2` (type: tts, cost-per-million-chars: 35.00)
- **THEN** `AppProperties.models["inworld"]` contains a `ModelCost` entry keyed by `inworld-tts-2` with type TTS and cost-per-million-chars 35.00, alongside the existing `inworld-tts-1.5-max` and `inworld-tts-1.5-mini` entries

#### Scenario: Multiple providers defined
- **WHEN** `application.yaml` contains models under `openrouter`, `inworld`, and `openai` providers
- **THEN** `AppProperties.models` contains three provider keys, each with their respective model entries

#### Scenario: No models defined
- **WHEN** `application.yaml` does not define any `app.models` entries
- **THEN** `AppProperties.models` is an empty map

### Requirement: Global stage-to-model defaults
The system SHALL support mapping pipeline stages to model defaults in `application.yaml` under `app.llm.defaults`. The supported stage names SHALL be `filter`, `dedup` and `compose`. Each default SHALL be an object with `provider` (string) and `model` (string) fields, referencing a model defined under `app.models.<provider>.<model>`. The defaults in `application.yaml` and the code-level `StageDefaults` fallbacks SHALL agree.

Every stage default SHALL be a model that clears the routing quantization floor, since a default that cannot route makes every generation for a podcast without an override fail with `404 No endpoints found`. A vendor-native model therefore SHALL NOT be a stage default.

A stage default SHALL name a pinned model release rather than a routing alias, so that the reasoning defaults a stage was verified against cannot change without notice.

All three stages SHALL default to `openrouter` / `deepseek/deepseek-v4.1-flash`. It is the strongest model available to each of them that clears the floor, and the prose it writes is what the compose stage is judged on, where the reasoning and coding indices that previously selected `z-ai/glm-5.3` are not. Its registry entry SHALL be priced at input 0.30, output 1.20 USD per Mtok: the vendor's own endpoint is cheaper but reports its quantization as `unknown`, so the floor rejects it, and the cheapest endpoint routing can actually select is what a default costs.

#### Scenario: Default stage mappings configured
- **WHEN** `application.yaml` contains `app.llm.defaults.filter`, `app.llm.defaults.dedup` and `app.llm.defaults.compose`, each with `provider: openrouter, model: deepseek/deepseek-v4.1-flash`
- **THEN** all three stages resolve to the `openrouter`/`deepseek/deepseek-v4.1-flash` model cost

#### Scenario: A stage default clears the routing floor
- **WHEN** the stage defaults are read at startup
- **THEN** none of them names a model whose every endpoint the quantization floor rejects

#### Scenario: Code fallbacks agree with the configuration
- **WHEN** `StageDefaults` is compared with `app.llm.defaults`
- **THEN** every stage names the same provider and model in both

#### Scenario: Default references non-existent model
- **WHEN** `application.yaml` contains `app.llm.defaults.filter` with `provider: openrouter, model: nonexistent` and no such model exists under `app.models.openrouter`
- **THEN** the system SHALL throw an error at pipeline runtime when the filter stage is invoked

### Requirement: Model resolution for a pipeline stage
The system SHALL resolve the model for a given pipeline stage using the following resolution chain: (1) check the podcast's `llm_models` JSON for a stage-specific override containing `{provider, model}`, (2) fall back to the global stage default from `app.llm.defaults`. The resulting `{provider, model}` pair SHALL be looked up in `app.models[provider][model]`. If the model is not found, the system SHALL return a `ResolvedModel` with `cost = null` (rather than throwing an exception).

#### Scenario: Podcast override takes precedence
- **WHEN** a podcast has `llm_models` set to `{"compose": {"provider": "openrouter", "model": "anthropic/claude-opus-4.7"}}` and the global default for compose is a different model
- **THEN** the compose stage uses the `openrouter`/`anthropic/claude-opus-4.7` model cost

#### Scenario: Global default used when no podcast override
- **WHEN** a podcast has `llm_models` set to `null` and the global default for filter is `{provider: openrouter, model: openai/gpt-5.4-nano}`
- **THEN** the filter stage uses the `openrouter`/`openai/gpt-5.4-nano` model cost

#### Scenario: Podcast override for one stage, default for another
- **WHEN** a podcast has `llm_models` set to `{"compose": {"provider": "openrouter", "model": "anthropic/claude-opus-4.7"}}` (no filter override) and the global default for filter is `{provider: openrouter, model: openai/gpt-5.4-nano}`
- **THEN** the filter stage uses `openai/gpt-5.4-nano` and the compose stage uses `anthropic/claude-opus-4.7`

#### Scenario: Unknown model name returns null cost
- **WHEN** a podcast has `llm_models` set to `{"filter": {"provider": "openrouter", "model": "nonexistent"}}` and no such model exists under `app.models.openrouter`
- **THEN** the system returns a `ResolvedModel` with `cost = null` (the pipeline proceeds without cost tracking for that stage)

### Requirement: Tavily research provider entry

The model registry SHALL include a `tavily` provider entry under `app.research.tavily` exposing a per-call price (`cost-per-call-cents`) used to compute `research_cost_cents` per episode. The provider entry SHALL be loaded into `AppProperties` and surfaced through `GET /config/defaults` so the frontend can determine whether Tavily research is available.

#### Scenario: Provider entry loads

- **WHEN** the application starts with `app.research.tavily.cost-per-call-cents=0.4` configured
- **THEN** `AppProperties.research.tavily.costPerCallCents` is `0.4`

#### Scenario: Defaults endpoint exposes research provider

- **WHEN** the frontend calls `GET /config/defaults`
- **THEN** the response includes a `research` section listing `tavily` with its per-call cost

### Requirement: The registry holds decision models

A model entry SHALL accept `type: decision` for a model served on OpenRouter's decisions endpoint. Decision models SHALL appear in `GET /config/defaults` `availableModels` with type `decision`, and `llmModels.gate` SHALL carry the configured gate default.

#### Scenario: Decision models are listed
- **WHEN** the registry holds `liquid/d1.3-ultra` with `type: decision`
- **THEN** `/config/defaults` lists it under `openrouter` with type `decision`
