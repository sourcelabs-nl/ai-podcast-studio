## Why

Inworld TTS-2 can run Reasoning before synthesis: a language model reads the chunk, the preceding turns and a short scene description, and writes a delivery direction that TTS-2 then performs. A spike on episode 308 showed it changes delivery noticeably, but with a loose role description the directions turn theatrical ("like a game show host") and the episode runs 9% slower. A tighter description brings tempo back to baseline. Making Reasoning an opt-in setting per podcast, with a controllable per-role context, lets us use it where it improves delivery without changing any podcast that does not ask for it.

## What Changes

- Podcasts on Inworld `inworld-tts-2` can enable Reasoning through `ttsSettings` (`"reasoning": "ON"`). Off by default; existing podcasts are unaffected.
- When enabled, every synthesize request carries `synthesisContext.reasoning: "REASONING_ON"` and a `reasoningContext` for the chunk's speaker, including the first chunk of an episode (which today sends no `synthesisContext` at all).
- The `reasoningContext` per speaker role comes from `ttsSettings` (`reasoningContext.<role>`), falling back to a built-in default per style that keeps directions small and natural and forbids casting a character. It is capped at Inworld's 600-character limit.
- Reasoning is not sent on models other than `inworld-tts-2` (it is unsupported on TTS-2 Flash and older models).
- The `reasoningInstruction` Inworld returns is logged per chunk, so the delivery of an episode can be traced afterwards.
- The podcast settings page shows a Reasoning switch and per-role context fields when the provider is Inworld and the model is `inworld-tts-2`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `inworld-tts`: adds requirements for opt-in Reasoning (request fields, per-role context and its default, model gating, first-chunk context, instruction logging) and for the settings page controls.

## Impact

- **Backend**: `InworldSynthesisOptions`, `InworldApiClient.buildSynthesisBody`, `InworldTtsProvider` (settings parsing, per-role context, logging), plus their unit tests.
- **Frontend**: the Inworld section of the podcast settings page (switch and text fields, gated on provider and model).
- **API**: no new endpoints; the new keys travel in the existing `ttsSettings` map, so no database migration.
- **Cost and latency**: Inworld does not bill `reasoningContext`; Reasoning adds a short step before each chunk's synthesis, so audio generation takes somewhat longer.
