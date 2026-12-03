---
okf_version: "0.2"
type: experiment
title: Reasoning directs almost every chunk, and a role context only partly restrains it
answers: deciding whether to enable Inworld Reasoning, or tuning the reasoningContext it reads
status: draft
model_version: inworld-tts-2
method: >
  Episode 308's stored dialogue script re-synthesised the way InworldTtsProvider
  sends it (same parsing, post-processing, chunking, steering tags, per-chunk
  delivery mode, previousRequests window of 3 chunks / 2000 characters, voices,
  speed 1.0, enhanceGeneration, audio settings and concatenation), with
  synthesisContext.reasoning REASONING_ON and a reasoningContext per role added.
  Durations, pauses (silencedetect at -35 dB, 0.3 s) and loudness range (ebur128
  LRA) measured on the concatenated audio; the reasoningInstruction of every
  response was kept.
varied: >
  Reasoning off or on; reasoningContext (a role description ending in
  "conversational, not theatrical", or a strict one forbidding characters and
  comparisons and keeping plain explanation neutral); delivery mode CREATIVE or
  BALANCED on chunks without a phoneme span.
held_fixed: episode 308's script (29 October 2026), its five fragment chunks (1, 2, 3, 12, 31), every other request field
runs: one full episode (43 chunks) with Reasoning and the role context; one run per variant of the five fragments
runs_reaching_model: all
cache_bypassed: not applicable, Inworld has no cache
stale_after: 2027-04-30T00:00:00Z
generated:
  by: claude-opus-5-5
  at: 2026-10-30T00:00:00Z
---

Reasoning writes a direction for nearly everything it is given: 42 of 43 chunks of
the full episode got one, including long, plain explanations by the expert. The
directions cast a character more often than not ("like a game show host
transitioning to rapid-fire questions", "like a detective spotting a glaring
inconsistency"), although the role context asked for conversational delivery.

With that role context the episode ran 797.5 s against 740.6 s for the stored
original, about 8% longer on an identical script. The fragments show where the
length comes from:

| variant (five fragments) | length | pauses over 0.3 s | LRA |
|---|---|---|---|
| no Reasoning, CREATIVE | 117.7 s | 26, 10.7 s | 2.7 LU |
| Reasoning, role context, CREATIVE | 128.7 s | 29, 12.6 s | 3.6 LU |
| Reasoning, strict context, CREATIVE | 120.3 s | 27, 11.3 s | 2.8 LU |
| Reasoning, strict context, BALANCED | 117.8 s | 30, 12.1 s | 2.8 LU |

The strict context brings length and dynamics back to the baseline, so the
slowdown is driven by the theatrical directions, not by Reasoning itself. It
restrains the wording only partly: directions moved from "like a ..." to "as if
...", every fragment still got one, and the lightning-round chunk got the same
game-show direction under BALANCED as under the role context. The model treats
reasoningContext as a style hint, not as a rule it must obey.

Not measured: whether any variant sounds better. That needs listening, and no
verdict has been given yet; the numbers above say only that the strict variants
cost no time.

Steering instructions can cost time on their own, as [[pace-reducing-steering-instructions]]
measured for an explicit slow-down cue. The directions here were theatrical rather
than pace cues, so that entry is a comparable cost, not an explanation. A
direction on a speaker's opening line may also over-commit, see
[[unanchored-opening-cues]]; whether Reasoning directions on first turns do was
not examined. The opt-in setting this would feed is
proposed in the OpenSpec change `inworld-tts-reasoning`.
