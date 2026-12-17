## Why

On Inworld TTS a `[laugh]` at the start of a sentence is rendered as laughter before anything funny has been said. Listeners hear it as forced and unnatural.

## What Changes

- The Inworld script guidelines tell the composer never to open a sentence or a turn with `[laugh]`, and to place it after the funny words or at the end of a turn.
- The Inworld post-processor drops a `[laugh]` that opens a sentence (at a line start, behind a leading delivery instruction, or after sentence-ending punctuation) when words follow it. A laugh inside a sentence or at the end of a turn is kept. Other sound tags are unaffected.

## Impact

- `InworldTtsProvider` (guidelines), `InworldScriptPostProcessor` (new step), their tests.
