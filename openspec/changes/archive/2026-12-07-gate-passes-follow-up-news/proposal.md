## Why

The already-covered gate (Jev `noul` question, threshold 0.8) excluded every follow-up about a covered topic, including a "fresh analysis, benchmark or follow-up". In episode 355 it gated 20 of 51 candidates, all about the week's most-discussed topics (MiniMax M4, Qwen 4, Gemini 4 Live, Artificial Analysis posts), and left a dry episode of single-source items. The clustering prompt already has a path for `CONTINUATION` with new developments, but gated articles never reached it.

## What Changes

- The gate asks a second `noul` question per candidate: does it report a development that no covered topic already describes (a different model, version or release, a launch of something covered only as teaser or announcement, new results or numbers).
- A candidate is excluded only when its already-covered answer is at or above `threshold` (0.8) AND its new-development answer is below the new `new-development-threshold` (0.5).
- A missing new-development answer counts as 0.0 (nothing new), so the gate never excludes less than a missing answer would imply.
- Both questions travel in the same batched call against the same shared state. The per-candidate chunk overhead estimate rises from 400 to 750 characters.
- The original already-covered proposition, the threshold, the batching and the overrule when the gate excludes everything are unchanged.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `article-dedup-filter`: the already-covered gate requirement now passes candidates that report a new development about a covered topic.

## Impact

- Code: `CoveredTopicGate` (second proposition, answer combination, chunk overhead), `AppProperties` and `application.yaml` (`app.llm.dedup.gate.new-development-threshold`), `CoveredTopicGateTest`.
- No API, schema or dependency changes.
- Behaviour: more candidates reach clustering, so the clustering prompt and its cost may grow slightly. The gate request carries two questions per candidate instead of one.
