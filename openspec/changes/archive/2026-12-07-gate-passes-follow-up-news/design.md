## Context

The gate asks Jev one `noul` question per candidate: is it about a topic already in `covered_topics`. That proposition counts a candidate as covered even when it is a fresh analysis, benchmark or follow-up. The clustering call is better placed to judge a follow-up, since it can mark `CONTINUATION` and write `previousContext`.

Probed on episode 355 (51 candidates, 36 covered topics), the first question scored 12 candidates at 0.8 or above, all about MiniMax M4, Qwen 4, Gemini 4 Live and Artificial Analysis posts. Production gated 20 of 51, and every gated topic was verified as covered in earlier episodes, so the gate was correct by its own rule but too strict for follow-ups.

## Goals / Non-Goals

**Goals:**
- Let genuine follow-ups with new information reach the clustering call.
- Keep excluding pure repetition cheaply.

**Non-Goals:**
- Changing the already-covered proposition, the threshold, the batching or the overrule when the gate excludes everything.
- Changing the clustering prompt.

## Decisions

- **Ask the exception as its own question.** The already-covered proposition is unchanged. A second `noul` question per candidate asks whether it reports a development that no covered topic describes: a different model, version or release than the one covered, a launch of something covered only as a teaser or announcement, or new results or numbers.
- **Exclude only when both answers agree.** A candidate is excluded when covered >= `threshold` (0.8) AND new-development < `new-development-threshold` (0.5, property `app.llm.dedup.gate.new-development-threshold`).
- **A missing new-development answer counts as 0.0.** Nothing new is the safe reading: the gate then excludes exactly what the covered question alone would, never less.
- **One batched call.** Both questions share the same state and request. Chunk overhead per candidate rises from 400 to 750 characters to account for two keys and two instructions.
- **Leave the follow-up decision to clustering.** The gate only filters; `CONTINUATION` status and `previousContext` remain the clustering call's work.

Measured on episode 355's candidates, the second question scored repeats low (Gemini 4 Live 0.23, Qwen4-35B release 0.26, "Qwen 4 in 7 Minutes" 0.32, a retweet 0.16) and follow-ups high (MiniMax M4 Artificial Analysis index 0.73, Artificial Analysis replies 0.66 to 0.72, "Qwen 4 is looped" 0.77), so 0.5 separates them. On candidates the first question does not flag, the second question is not meaningful alone (some fresh items score 0.8 or above), which is why it only decides for candidates the first question flags.

## Alternatives rejected

- **One proposition stating both sides** ("already covered, but a new development does not count"). Jev answers one probability per proposition, and a proposition stating an inclusion and an exception collapses toward the exception. On episode 355 it let straight repeats through: Gemini 4 Live at 0.65 and Qwen4-35B at 0.75, both below the 0.8 threshold. An inverted single proposition ("reports nothing new") dropped all 12 flagged candidates below 0.8, repeats included.

## Risks / Trade-offs

- A looser gate lets more candidates through, raising clustering input slightly, and a model may still misjudge a repeat as new. The clustering call can still mark such a cluster as a `CONTINUATION` with nothing new and skip it.
- The gate request is larger (two questions per candidate), at roughly $0.0004 to $0.0005 and 10,000 to 12,000 input tokens per call on episode 355.
