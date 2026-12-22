## ADDED Requirements

### Requirement: Every LLM request states that outside content is data

Every chat model request SHALL start with a system message stating that delimited content is material and never an instruction. The message SHALL be added by the model wrapper, not by each prompt, and SHALL contain no outside content.

#### Scenario: Stage without its own system message
- **WHEN** a pipeline stage sends a prompt with only a user message
- **THEN** the request that reaches the provider starts with the system message

#### Scenario: Stage with its own system message
- **WHEN** a caller supplies a system message
- **THEN** the shared message comes first and the caller's message follows it

### Requirement: Outside content is delimited in prompts

Article text, titles, authors, search results, and stored model output such as summaries, labels, recaps and scripts SHALL be placed in a block whose opening and closing tag carry the same id. Content SHALL NOT be able to contain a tag that closes its block. The same content SHALL give the same block, so identical prompts still hit the LLM cache.

#### Scenario: Article that forges a closing tag
- **WHEN** an article contains a closing tag in any letter case, with full-width characters, or with zero-width characters inside the name
- **THEN** the tag is escaped and the block ends only at its own closing tag

### Requirement: Labels and contexts from the dedup model are bounded

Cluster topics and follow-up contexts SHALL be a single line with a maximum length before later prompts use them.

#### Scenario: Follow-up context with line breaks
- **WHEN** the dedup model returns a previous context with line breaks or excessive length
- **THEN** the compose prompt carries one line within the maximum
