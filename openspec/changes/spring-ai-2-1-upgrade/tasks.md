## 1. Dependencies and Configuration

- [x] 1.1 Bump `spring-ai.version` in `pom.xml` from 2.0.1 to 2.1.0
- [x] 1.2 Bump `spring-boot-starter-parent` in `pom.xml` from 4.1.1 to 4.2.0
- [x] 1.3 Add `OpenAiDecisionAutoConfiguration` to `spring.autoconfigure.exclude` in `src/main/resources/application.yaml`
- [x] 1.4 Add `OpenAiDecisionAutoConfiguration` to `spring.autoconfigure.exclude` in `src/test/resources/application.yaml`

## 2. Behaviour Review

- [x] 2.1 Review `ChatClient` `.entity()` handling of `ContentFilteredException` in `ResearchPlanner.plan`
- [x] 2.2 Review null entity handling in `ArticleScoreSummarizer` and `ScriptJudge`
- [x] 2.3 Review unknown finish reason handling in `TopicDedupFilter.abnormalFinishReason`

## 3. Verification

- [x] 3.1 `mvn test` passes (2061 tests)
- [x] 3.2 Restart the application and confirm it starts without OpenAI credentials in configuration
- [ ] 3.3 Live check: one episode run with score, dedup and compose calls recording cost in `llm_call`
