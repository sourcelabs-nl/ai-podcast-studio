# Spec Delta

## MODIFIED Requirements

### Requirement: Recovery through the half-open state restores the whole host

An open host breaker SHALL be probed again within five minutes. `wait-duration-in-open-state` SHALL be 5 minutes or less, so that an open breaker reaches its half-open state within five minutes and permits exactly one call through, rejecting the rest. A successful probe SHALL close the breaker; a failing probe SHALL reopen it.

When a poll succeeds while the host's breaker is not closed, the system SHALL reset `consecutiveFailures` to 0 and `lastFailureType` to null on the host's other enabled sources. Without this the breaker would close while each sibling still sat on its own accumulated backoff, so a recovered host would return over days rather than at its normal interval.

#### Scenario: Open breaker is probed within five minutes
- **WHEN** a host's breaker is open and a poll round starts after `wait-duration-in-open-state` has elapsed
- **THEN** exactly one of the host's due sources is polled as the half-open probe, and the others are skipped

#### Scenario: Successful probe closes the breaker and polling resumes
- **WHEN** a host's breaker is half-open and the permitted probe succeeds
- **THEN** the breaker closes and the host's remaining sources are polled in the same round

#### Scenario: Failing probe reopens the breaker
- **WHEN** a host's breaker is half-open and the permitted probe fails permanently
- **THEN** only that one request was issued, the remaining sources are skipped, and the breaker is open again

#### Scenario: Recovery restores the host's siblings
- **WHEN** a host's breaker is tripped and a poll of one of its sources succeeds
- **THEN** every other enabled source on that host has `consecutiveFailures = 0` and `lastFailureType = null`

#### Scenario: Recovered host polls on its normal interval
- **WHEN** a host has recovered and its sources have `pollIntervalMinutes = 30`
- **THEN** those sources are next due 30 minutes after `lastPolled`, not on the 24-hour backoff cap

#### Scenario: Failed probe leaves siblings untouched
- **WHEN** a host's breaker is tripped and the probe fails
- **THEN** no sibling's failure state is reset

#### Scenario: Success on a closed breaker changes only that source
- **WHEN** a source polls successfully while its host's breaker is closed
- **THEN** only that source's own failure counters are reset
