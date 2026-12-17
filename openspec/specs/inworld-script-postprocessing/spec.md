# Capability: Inworld Script Post-processing

## Purpose

Sanitises LLM-composed scripts for Inworld TTS: markdown and emoji removed, sound tags normalised, and delivery directions forwarded only where the model understands them and only when they colour rather than flatten the read.

## Requirements

### Requirement: Inworld script post-processor sanitizes LLM output
The system SHALL provide an `InworldScriptPostProcessor` object with a `process(script: String, retainSteeringInstructions: Boolean = false): String` method that sanitizes LLM-generated scripts for Inworld TTS consumption. The post-processor SHALL apply transformations in the following order:
1. Convert double-asterisk emphasis (`**word**`) to single-asterisk emphasis (`*word*`)
2. Strip markdown headers (lines starting with `#`)
3. Strip markdown bullet points (lines starting with `- ` or `* ` — only when followed by a space to preserve `*emphasis*`)
4. Convert markdown links `[text](url)` to just `text`
5. Strip emoji characters
6. Resolve bracketed tags according to the rules below

Bracketed tag handling SHALL be deliberate rather than a side effect of the tag pattern. For each `[...]` tag remaining after markdown links have been resolved:
- A documented Inworld sound name (`sigh`, `laugh`, `breathe`, `cough`, `clear throat`, `yawn`) SHALL be kept and normalised to lowercase with a space, so a legacy `[clear_throat]` is rewritten to `[clear throat]`
- Any other tag whose content is alphabetic (letters, spaces, apostrophes, commas and hyphens), including `[reset]`, is a steering instruction. It SHALL be kept when `retainSteeringInstructions` is true and stripped otherwise, because a model that does not support steering reads the tag aloud
- Any remaining tag (for example a numeric citation marker such as `[1]`) SHALL be stripped

The provider SHALL pass `retainSteeringInstructions = true` only for models that support steering (`inworld-tts-2`).

#### Scenario: Double asterisks converted to single
- **WHEN** the script contains `**important**`
- **THEN** the post-processor converts it to `*important*`

#### Scenario: Single asterisks preserved
- **WHEN** the script contains `*emphasis*`
- **THEN** the post-processor leaves it unchanged

#### Scenario: Markdown headers stripped
- **WHEN** the script contains a line `## Breaking News`
- **THEN** the post-processor removes the entire line

#### Scenario: Markdown bullets stripped
- **WHEN** the script contains a line `- First item`
- **THEN** the post-processor removes the bullet prefix, keeping only `First item`

#### Scenario: Emphasis asterisks at line start not stripped as bullets
- **WHEN** the script contains `*stressed word* in a sentence`
- **THEN** the post-processor preserves the line unchanged (does not treat `*` as a bullet)

#### Scenario: Markdown links converted to plain text
- **WHEN** the script contains `[Anthropic](https://anthropic.com)`
- **THEN** the post-processor converts it to `Anthropic`

#### Scenario: Emojis stripped
- **WHEN** the script contains an emoji
- **THEN** the post-processor removes it

#### Scenario: Supported non-verbal tags preserved
- **WHEN** the script contains `[sigh] I can't believe it`
- **THEN** the post-processor preserves the `[sigh]` tag

#### Scenario: Documented sound name with a space preserved
- **WHEN** the script contains `[clear throat] Right, moving on`
- **THEN** the post-processor preserves the `[clear throat]` tag

#### Scenario: Legacy underscore sound name corrected
- **WHEN** the script contains `[clear_throat]`
- **THEN** the post-processor rewrites it to `[clear throat]`

#### Scenario: Steering instruction retained on a steering-capable model
- **WHEN** `process("[warm and conversational] Welcome.", retainSteeringInstructions = true)` is called
- **THEN** the `[warm and conversational]` tag is preserved

#### Scenario: Steering instruction stripped on a model without steering
- **WHEN** `process("[warm and conversational] Welcome.")` is called
- **THEN** the tag is removed, producing `Welcome.`

#### Scenario: Single-word instruction handled the same as a multi-word one
- **WHEN** the script contains `[excited]` and `[say excitedly]`
- **THEN** both are retained when steering is enabled and both are stripped when it is not

#### Scenario: Reset tag follows the steering rule
- **WHEN** the script contains `[reset]`
- **THEN** it is retained when steering is enabled and stripped when it is not

#### Scenario: Non-alphabetic tags always stripped
- **WHEN** the script contains `[1]`
- **THEN** the tag is removed regardless of whether steering is enabled

#### Scenario: Multiple transformations applied together
- **WHEN** the script contains `## Intro\n**Welcome** to the show! [excitedly] Let's begin.` and steering is disabled
- **THEN** the post-processor produces `*Welcome* to the show! Let's begin.`

### Requirement: Inworld provider applies post-processing before TTS generation
The `InworldTtsProvider` SHALL apply `InworldScriptPostProcessor.process()` to the script text before passing it to `TextChunker` or the Inworld API, passing `retainSteeringInstructions` according to whether the resolved model supports steering. For monologue styles, the full script SHALL be post-processed. For dialogue styles, each `DialogueTurn.text` SHALL be post-processed individually.

The provider SHALL additionally apply `InworldScriptPostProcessor.stripLeadingInstruction()` to the first chunk of each speaker's opening, and to that chunk only. A speaker's opening is the monologue script, or each role's first dialogue turn. This SHALL happen after chunking and after steering re-emission, so the instruction is removed from the unanchored request while the chunks that follow keep the re-emitted copy.

#### Scenario: Monologue script post-processed before chunking
- **WHEN** a monologue script with markdown artifacts is sent to `InworldTtsProvider`
- **THEN** the provider post-processes the script before chunking and sending to the API

#### Scenario: Dialogue turns post-processed individually
- **WHEN** a dialogue script with unsupported `[emotion]` tags is sent to `InworldTtsProvider` on a model without steering
- **THEN** each turn's text is post-processed before chunking and sending to the API

#### Scenario: Steering retention follows the resolved model
- **WHEN** the resolved model is `inworld-tts-2`
- **THEN** the provider post-processes with `retainSteeringInstructions = true`

#### Scenario: Opening chunk of a monologue is stripped
- **WHEN** a monologue script on `inworld-tts-2` opens with `[with quiet awe] Picture someone with a laptop.` and fits in one chunk
- **THEN** the API receives `Picture someone with a laptop.` with no instruction

#### Scenario: Each role's first dialogue turn is stripped
- **WHEN** a dialogue script's first host turn opens with `[with quiet awe]` and its first co-host turn opens with `[measured and clear]`
- **THEN** neither request carries an instruction

#### Scenario: A role's later turn is not stripped
- **WHEN** the host has already spoken and a later host turn opens with `[excited and fast]`
- **THEN** that turn's request still carries `[excited and fast]`

### Requirement: Delivery directions that flatten or distort a read are dropped
`InworldScriptPostProcessor` SHALL strip a steering instruction whose content names a delivery that removes expression, reduces audibility, or slows the read, instead of forwarding it to the engine.

The flattening and distorting words covered SHALL include `deadpan`, `monotone`, `monotonous`, `flat`, `flatly`, `robotic`, `mechanical`, `emotionless`, `expressionless`, `lifeless`, `dull`, `bored`, `disinterested`, `uninterested`, `whisper`, `whispering`, `whispered`, `muttering`, `mumbling`, `shouting`, `shouted`, `screaming` and `yelling`.

The pace-reducing words covered SHALL include `measured`, `slow`, `slowly`, `slower`, `deliberate`, `deliberately`, `unhurried`, `leisurely`, `languid`, `ponderous`, `plodding`, `sluggish`, `halting` and `drawling`. A pace instruction is obeyed across the whole turn: `[measured and clear]` on a 601-character expert turn in the middle of episode 208 was synthesised four times at 45.6 to 47.9 seconds against 35.6 to 36.7 seconds for the same text without it, a 27% stretch with no overlap between the two sets of samples. Preceding audio in the same voice does not soften it, so the drop SHALL apply wherever the cue appears and not only at a speaker's entrance.

A direction that adds warmth, energy or brightness SHALL be forwarded unchanged.

The match SHALL be on whole words within the instruction, so a phrase such as `[in a deadpan tone]` or `[measured and clear]` is caught and not only the bare word. Each drop SHALL be logged so the suppression is visible.

Stripping is the safe direction: the turn falls back to neutral delivery, which is never wrong, whereas a forwarded instruction is obeyed literally. `[deadpan]` on an expert turn a quarter of the way into episode 194 produced roughly 25 seconds of flat, expressionless delivery that a listener noticed. A false positive costs a little colour; a false negative costs part of an episode.

#### Scenario: A bare flattening cue is dropped
- **WHEN** a turn opens with `[deadpan]` and `retainSteeringInstructions` is true
- **THEN** the tag is removed and the turn's words are left unchanged

#### Scenario: A flattening word inside a phrase is dropped
- **WHEN** a turn opens with `[in a deadpan tone]`
- **THEN** the whole tag is removed

#### Scenario: A pace-reducing cue is dropped
- **WHEN** a turn opens with `[measured and clear]` and `retainSteeringInstructions` is true
- **THEN** the tag is removed and the turn's words are left unchanged

#### Scenario: A cue that adds energy is forwarded
- **WHEN** a turn opens with `[bright and quick]`
- **THEN** the tag is kept, because it colours the read rather than flattening or slowing it

#### Scenario: An expressive cue is still forwarded
- **WHEN** a turn opens with `[warm and conversational]`
- **THEN** the tag is kept, because it colours the read rather than flattening or slowing it

#### Scenario: Reset is still forwarded
- **WHEN** a turn contains `[reset]`
- **THEN** the tag is kept, since returning to neutral delivery is neither flattening nor slowing

#### Scenario: Sound tags are unaffected
- **WHEN** a turn contains `[sigh]` or `[laugh]`
- **THEN** the tag is kept as a sound, regardless of the suppression rule

#### Scenario: A dropped cue cannot be re-emitted onto later chunks
- **WHEN** a suppressed instruction is stripped and the turn is then split into several chunks
- **THEN** no chunk carries the instruction, because suppression happens before chunking and steering re-emission

### Requirement: Post-processor strips a delivery instruction from the script opening
The system SHALL provide `InworldScriptPostProcessor.stripLeadingInstruction(text: String): String`, which removes a bracketed delivery instruction occupying the very start of `text`, together with a single following space.

The function SHALL remove the leading tag only when it is a steering instruction as defined by `isSteeringInstruction`. A leading documented sound name such as `[laugh]` SHALL be kept, because a sound is not a character direction. Text with no leading bracketed tag SHALL be returned unchanged, and an instruction that appears anywhere other than the start SHALL be left in place.

This exists because a speaker's first synthesis request has no preceding audio in that voice to anchor the read: the script's opening request gets no `synthesisContext.previousRequests` at all, and a later speaker's entrance gets context that was spoken by someone else. With nothing of its own to imitate, Inworld treats a delivery instruction as the whole character of the delivery rather than a colouring of an established one, so a cue such as `[with quiet awe]` turns a cold open into a hushed bedtime story and `[measured and clear]` drags an expert's opening reply out by roughly a quarter.

#### Scenario: Leading delivery instruction removed
- **WHEN** `stripLeadingInstruction("[with quiet awe] Picture someone with a laptop.")` is called
- **THEN** it returns `Picture someone with a laptop.`

#### Scenario: Leading sound tag kept
- **WHEN** `stripLeadingInstruction("[laugh] I can't believe it.")` is called
- **THEN** the text is returned unchanged, including the `[laugh]` tag

#### Scenario: Instruction that is not leading is kept
- **WHEN** `stripLeadingInstruction("Picture this. [brightening] And then it shipped.")` is called
- **THEN** the text is returned unchanged

#### Scenario: Untagged text unchanged
- **WHEN** `stripLeadingInstruction("Welcome to the show.")` is called
- **THEN** the text is returned unchanged

### Requirement: Inworld sound tag recognition
The post-processor SHALL recognise the sound names Inworld documents — `sigh`, `laugh`, `breathe`, `cough`, `clear throat`, `yawn` — case-insensitively, and SHALL rewrite an underscore in a name to a space so the legacy `[clear_throat]` spelling reaches Inworld as `[clear throat]`. A recognised sound SHALL be emitted in its documented spelling and SHALL be kept on every model, because a sound is not a steering instruction.

The post-processor SHALL additionally fold near-misses of those names onto the documented spelling: the plural and participle forms of each name (`laughs`, `laughing`, `sighs`, `sighing`, `breathes`, `breathing`, `breath`, `coughs`, `coughing`, `yawns`, `yawning`), `laughter`, the `chuckle` family (`chuckle`, `chuckles`, `chuckling`, all onto `laugh`), and the `clears throat` and `throat clear` phrasings. Without the fold an unrecognised name becomes a steering instruction, so `[laughs]` does not cost a laugh: it asks for the remainder of the turn to be read laughing, and the provider re-emits that direction onto every following chunk of the turn.

The fold SHALL cover only near-misses of the documented names. A free-form delivery direction SHALL remain a steering instruction and keep its existing handling.

#### Scenario: Documented sound name preserved
- **WHEN** `process("[laugh] Right, because why not.")` is called
- **THEN** the tag is preserved as `[laugh]`

#### Scenario: Plural sound name folded onto the documented spelling
- **WHEN** `process("[laughs] Right, because why not.", retainSteeringInstructions = true)` is called
- **THEN** the result is `[laugh] Right, because why not.`

#### Scenario: Chuckle folded onto laugh
- **WHEN** `normalizeSoundName("chuckles")` is called
- **THEN** it returns `laugh`

#### Scenario: A folded name is a sound, not an instruction
- **WHEN** `isSteeringInstruction("laughs")` is called
- **THEN** it returns false, and `process("[laughs] Right.")` keeps the tag even with steering instructions disabled

#### Scenario: A delivery direction is not folded
- **WHEN** `normalizeSoundName("warm and conversational")` or `normalizeSoundName("light")` is called
- **THEN** it returns null, and the tag is handled as a steering instruction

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
