# Design

## Context

The `source-host` breaker in `src/main/resources/application.yaml` uses a sliding window of size 3 with a 100% failure threshold. Sources sharing a host share the breaker. A host with three sources fills the window in one poll round, so the breaker opens after one round of permanent failures. The poll round runs every 60 seconds.

An open breaker stays open for `wait-duration-in-open-state`, then moves to half-open and permits one call. See proposal.md for the incident that motivates the short wait.

## Goals / Non-Goals

**Goals:**
- A host whose failures were transient recovers within five minutes.
- A host that is still down costs at most one request per five minutes.

**Non-Goals:**
- Changing the sliding window size or failure threshold.
- Changing how permanent and transient failures are classified.
- Persisting breaker state across restarts.

## Decisions

- **`wait-duration-in-open-state` is 5m.** It bounds recovery time: an open host breaker reaches half-open within five minutes. With a 60-second poll round, the probe runs about every fifth round. Resilience4j permits one call in half-open state, so each down host costs one request per five minutes.
- **A guard test reads the production config.** `SourceHostBreakerConfigTest` loads `application.yaml` and asserts the wait is at most five minutes. Raising the value later fails the test instead of silently restoring a long outage.

## Risks / Trade-offs

- A host that is down gets one request per five minutes. The cost is small, and each probe is logged as a normal failure.
- The probe is one source's request. If that source is the one that fails while its siblings are healthy, the breaker reopens and the siblings skip until the next probe, up to five minutes later.
