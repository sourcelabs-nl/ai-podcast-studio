# Design

## Context

Spring AI 2.1 adds `OpenAiDecisionAutoConfiguration`. At startup it builds an OpenAI client and fails when no API key is configured. This application stores provider credentials in the database and resolves them per user at call time (see `user-api-keys`). The startup-time client is therefore unused and blocks startup.

## Goals / Non-Goals

**Goals:**
- Move to Spring AI 2.1.0 and Spring Boot 4.2.0, the Boot version Spring AI 2.1.0 is built against.
- Keep the application starting without any OpenAI credentials in configuration.

**Non-Goals:**
- Adopting Spring AI Agent.

## Decisions

**Exclude `OpenAiDecisionAutoConfiguration` by class name.** The class is added to `spring.autoconfigure.exclude` in main and test `application.yaml`, next to the other excluded OpenAI auto-configurations. Alternative: set a placeholder API key. Rejected, because a placeholder key would hide a missing real key and keeps a client that is never used.

**Review behaviour changes instead of changing code.** The 2.1 changes were checked against the call sites:
- `ChatClient` `.entity()` throws `ContentFilteredException` on a filtered response. `ResearchPlanner.plan` catches all exceptions and falls back to searching the subjects.
- `responseEntity()` returns a null entity. `ArticleScoreSummarizer` and `ScriptJudge` handle null.
- Unknown finish reasons are kept instead of mapped to null. `TopicDedupFilter.abnormalFinishReason` logs a warning for them. This logging is intended.

## Risks / Trade-offs

- **[A future Spring AI auto-configuration requires credentials at startup]** → Exclude it the same way and record the reason next to the exclude list.
- **[Filtered LLM responses surface as exceptions]** → `ResearchPlanner.plan` catches all exceptions and falls back. The live episode run (see tasks) checks the other call sites.

## Migration Plan

Deploy by replacing the application build with the new `pom.xml`. Rollback is a revert of the `pom.xml` and `application.yaml` changes.
