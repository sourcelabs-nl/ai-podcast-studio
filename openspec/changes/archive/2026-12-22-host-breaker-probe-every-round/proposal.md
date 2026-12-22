# Proposal

## Why

The per-host circuit breaker for source polling opens when a host's sources fail. A host with exactly three sources fills the sliding window (size 3, 100% threshold) with one permanent failure per source in a single poll round. One bad round then blocks the whole host until the open state ends.

On 2026-12-20 at 22:45 CET, the three X feeds on rss.narro.info each failed once. Narro recovered quickly, but the app skipped it for about 22 hours. A model release announcement reached the app only via Hacker News.

## What Changes

- `resilience4j.circuitbreaker.configs.source-host.wait-duration-in-open-state` is 5m. An open host breaker permits one half-open probe at most every five minutes, about every fifth 60-second poll round.
- A successful probe closes the breaker, and the rest of the host polls in that round. A failing probe reopens the breaker, and only that round's other sources on the host are skipped.
- A test, `SourceHostBreakerConfigTest`, reads the production `application.yaml` and asserts that the open-state wait is at most 5 minutes. It fails on `PT24H`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities
- `source-host-circuit-breaker`: an open host breaker is probed again within five minutes.

## Impact

- `src/main/resources/application.yaml`: `source-host` breaker config, `wait-duration-in-open-state` set to 5m.
- `src/test/kotlin/com/aisummarypodcast/source/SourceHostBreakerConfigTest.kt`: test that guards the wait against five minutes.
- `openspec/specs/source-host-circuit-breaker/spec.md`: recovery requirement updated through this change's delta spec.
- No API, schema, or dependency changes. Breaker state is not persisted, so no data migration is needed.
