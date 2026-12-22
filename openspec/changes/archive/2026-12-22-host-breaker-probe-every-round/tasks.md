# Tasks

## 1. Configuration

- [x] 1.1 Set `wait-duration-in-open-state` for `source-host` to 5m in `src/main/resources/application.yaml`

## 2. Tests

- [x] 2.1 Add `SourceHostBreakerConfigTest` that reads the production `application.yaml` and asserts the open-state wait is at most five minutes
- [x] 2.2 Confirm the test fails on `PT24H`
- [x] 2.3 Run the full test suite and confirm it is green

## 3. Specification

- [x] 3.1 Write the MODIFIED requirement in `specs/source-host-circuit-breaker/spec.md` stating an open host breaker is probed again within five minutes
