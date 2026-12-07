## 1. Gate

- [x] 1.1 Add the new-development proposition and ask it beside the already-covered proposition in the same batched call
- [x] 1.2 Exclude a candidate only when covered >= `threshold` and new-development < `new-development-threshold`; a missing new-development answer counts as 0.0
- [x] 1.3 Add `app.llm.dedup.gate.new-development-threshold` (0.5) to `AppProperties` and `application.yaml`
- [x] 1.4 Raise the per-candidate chunk overhead from 400 to 750 characters
- [x] 1.5 Update the KDoc on both propositions to state the reason

## 2. Tests

- [x] 2.1 Update `CoveredTopicGateTest` for both questions, the combined exclusion rule and the missing-answer case
- [x] 2.2 Run `mvn test`

## 3. Verification

- [x] 3.1 Live probe: compare the single-proposition variants and the second question on episode 355 candidates
- [x] 3.2 Live end-to-end preview run after restart: gate and cluster-size log lines appear
