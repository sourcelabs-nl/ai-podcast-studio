## Why

Spring AI 2.1.0 went GA on 2026-11-20. It is the base for the Spring AI Agent incubator, which is evaluated separately. Spring AI 2.1.0 is built and tested against Spring Boot 4.2.0, so Boot moves with it. This change moves the application to both versions.

## What Changes

- Bump `spring-ai.version` in `pom.xml` from 2.0.1 to 2.1.0.
- Bump `spring-boot-starter-parent` in `pom.xml` from 4.1.1 to 4.2.0.
- Spring AI 2.1 adds `OpenAiDecisionAutoConfiguration`. It builds an OpenAI client at startup and fails without an API key. This application keeps provider credentials in the database, so the auto-configuration is added to `spring.autoconfigure.exclude` in `src/main/resources/application.yaml` and `src/test/resources/application.yaml`, next to the other excluded OpenAI auto-configurations.
- Review of Spring AI 2.1 behaviour changes. No code change is needed:
  - `ChatClient` `.entity()` throws `ContentFilteredException` on a filtered response. `ResearchPlanner.plan` already catches every exception and falls back to searching the subjects.
  - `responseEntity()` returns a null entity. `ArticleScoreSummarizer` and `ScriptJudge` already handle null.
  - Unknown finish reasons are kept instead of mapped to null. `TopicDedupFilter.abnormalFinishReason` logs a warning for them. This is intended.

## Capabilities

### New Capabilities

_(none)_

### Modified Capabilities

- `user-api-keys`: The application starts without any OpenAI credentials in configuration. Provider credentials are read from the database at call time.

## Impact

- **Dependencies**: `pom.xml` parent and Spring AI versions.
- **Configuration**: `spring.autoconfigure.exclude` in main and test `application.yaml`.
- **Runtime**: Application startup no longer requires an OpenAI API key.
- **Code**: No application code changes. Behaviour changes were reviewed in `ResearchPlanner`, `ArticleScoreSummarizer`, `ScriptJudge`, and `TopicDedupFilter`.

## Out of Scope

- Adopting Spring AI Agent.
