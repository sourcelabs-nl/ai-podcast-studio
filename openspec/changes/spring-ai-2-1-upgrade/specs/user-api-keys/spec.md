# Spec Delta

## ADDED Requirements

### Requirement: Startup does not require OpenAI credentials in configuration
The application SHALL start without any OpenAI credentials in configuration. Provider credentials are read from the database at call time.

#### Scenario: Application starts without an OpenAI API key
- **WHEN** the application starts with no OpenAI API key in configuration or environment
- **THEN** the application starts successfully

#### Scenario: Provider credential is read at call time
- **WHEN** an LLM or TTS call is made for a user
- **THEN** the provider credential is resolved from the database for that user
