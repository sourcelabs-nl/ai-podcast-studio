## ADDED Requirements

### Requirement: A laugh never opens a sentence

The Inworld script guidelines SHALL instruct the composer never to open a sentence or a turn with `[laugh]`, and to place it after the funny words or as the last thing in a turn. The post-processor SHALL drop a `[laugh]` that opens a sentence and has words after it: at the start of a line, behind leading delivery instructions (which are kept), or after sentence-ending punctuation. A `[laugh]` inside a sentence or at the end of a turn, and every other sound tag, SHALL be kept.

#### Scenario: Laugh opens a turn
- **WHEN** the script text is `[laugh] Right, because why not.`
- **THEN** the processed text is `Right, because why not.`

#### Scenario: Laugh opens a later sentence
- **WHEN** the script text is `That shipped. [laugh] Anyway, next story.`
- **THEN** the processed text is `That shipped. Anyway, next story.`

#### Scenario: Laugh behind a delivery instruction
- **WHEN** steering instructions are retained and the text is `[warm and playful] [laugh] Okay, fair.`
- **THEN** the processed text is `[warm and playful] Okay, fair.`

#### Scenario: Laugh after the funny words
- **WHEN** the text is `That is absurd [laugh], honestly.` or ends a turn as `That is absurd. [laugh]`
- **THEN** the laugh is kept

#### Scenario: Other sound tags
- **WHEN** the text is `[sigh] Well. [breathe] Fine.`
- **THEN** it is unchanged
