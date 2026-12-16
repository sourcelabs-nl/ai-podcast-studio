---
okf_version: "0.2"
type: experiment
title: A general-purpose harness is not what separates an agent from the pipeline: with the pipeline's tools, config and even its exact selection, the pipeline still wins most blind comparisons, on how the script is written
answers: someone claims agents should be built on a generic harness such as Claude Code because quality sits in tools and context, or asks what a general-purpose agent, with or without our tools, costs, produces and misses compared with the episode pipeline, or why the dedup gate excluded nothing in an agent run
status: draft
method: >
  2026-12-14 and 2026-12-15. Source episode 361 of The Daily Agentic AI
  Podcast (interview style, target 1500 words, window 2026-12-11T15:00Z to
  2026-12-14T15:00Z). Pipeline arm: episode 361 as produced in production, plus
  three compose replays through the experiments API (episodes 362 to 364, same 23
  selected articles). Agent arms, all Claude Code 2.x headless (`claude -p
  --safe-mode --max-budget-usd 15`, no user CLAUDE.md, skills, hooks or MCP
  servers), three runs each, input the 571 raw articles of the window (bodies
  included, about 1.1 MB), the recaps of the six previous episodes and the podcast
  settings. Arm A: no domain logic, a one-page brief condensed from the compose
  prompt, Haiku, Sonnet or Opus writes. Arm B': the pipeline's prompts for
  scoring, dedup and compose given as skills, Sonnet does all of it in context, no
  tools. Arm B: Python tools for score, dedup, cluster and compose running the
  pipeline's prompts on DeepSeek v4.1 Flash through OpenRouter, Sonnet
  orchestrating, an 18-line instruction, relevance threshold 5, no history block
  in dedup. Arm B v2: arm B with the production configuration (threshold 7,
  the app's historical-articles block from the last 7 episodes, the real podcast
  id for the variety rotation, sponsor block, TTS guidelines, tag repair,
  topic-order block, the app's default 1500-word budget, an instruction to drop no
  cluster and compose once). Control: only the compose tool, fed the 23 articles,
  cluster topics and 6 follow-up lines episode 361 actually used, once with
  deepseek-v4.1-flash-1214 and once with -1017 (what episode 361 used). Web search
  and research were off in arms B', B, B v2 and the control. A first round of arm A
  with a wrong episode date in the input is not counted. Judging: (1) a replica of
  ScriptJudge plus AttentionScoring (same prompt and formula; it reproduced the
  app's stored 0.872 for episode 361 exactly); (2) a blind pairwise editor
  judgement (scripts labelled A and B, each pair in both orders; news selection,
  avoiding repeats, depth, listenability, overall), by Claude Opus 5.5 through
  Claude Code and by openai/gpt-6.3-astra through OpenRouter (reasoning low); for
  B' only the Opus judge; for B v2 also an Opus variant told each script's word
  count. Each result is 9 pairs x 2 orders = 18 verdicts per judge.
model_version: claude-haiku-5-5, claude-sonnet-5-5 and claude-opus-5-5 (arm A writer), claude-sonnet-5-5 (orchestrator in B', B, B v2 and the control), deepseek/deepseek-v4.1-flash-1017 (episode 361 compose and filter) and -1214 (replays and tools) at reasoning effort medium, typesafe/jev-1.13 (episode 361 gate) and liquid/d1.3-ultra (current gate), claude-opus-5-5 and openai/gpt-6.3-astra (judges)
stale_after: 2027-03-15T00:00:00Z
generated:
  by: claude-opus-5-5
  at: 2026-12-15T00:00:00Z
---

# A general-purpose agent against the episode pipeline

## Hypothesis

H1: a general-purpose agent harness given the right tools and context produces
output of the same quality as a fully custom-built system. H0: the custom system
produces better output. "Same quality" means the harness wins roughly as many of
the blind pairwise judgements (Opus and GPT juries, 18 comparisons each) as the
custom system; the attention score is a second measure and cost a secondary one.
The faster development a generic harness would allow is what makes the question
worth answering.

The custom system under test is the episode pipeline, tested on the script, the
part that carries editorial judgement: selecting from the raw articles, skipping
what recent episodes covered, and writing the interview. Fetching, TTS and
publishing were out of scope. That the pipeline is a workflow does not narrow
the hypothesis: a general-purpose harness can also generate or run a
deterministic workflow when told to (Claude Code workflows, for example). That
was not tested here: in arm B v2 and the control the steps are our tools, not a
workflow the harness wrote. H0 cannot be tested cleanly either, because the
measured gap is between two compose steps, not between two harnesses.

Size of the harness: the pipeline's agent package is 864 lines of 25,511 lines of
Kotlin (about 3 percent); the ported domain files (scoring, dedup, gate, compose,
tag validation, variety, eligibility) are 3,232 lines.

## Setup, arm A (no domain logic)

| | Agent (Claude Code, Sonnet) | Pipeline |
|---|---|---|
| Input | 571 raw articles, recent episodes, settings, one-page brief | the same window, through scoring, dedup gate, clustering, research, compose |
| Scripts | 3 (runs 4 to 6) | 4 (episode 361 and replays 362 to 364) |
| Selection | its own, per run | 23 articles, the same in all four |
| Web search | allowed, at most 5 | Tavily research, 3 searches |
| Writing model | Claude Sonnet 5.5, or Claude Haiku 5.5 | DeepSeek v4.1 Flash, reasoning effort medium (11,600 to 23,800 reasoning tokens per compose); scoring and dedup without reasoning |

Each agent run got a fresh working directory with only its input files. The
brief kept the compose prompt's hard rules (tags, turn length, teaser,
cliffhangers, humor, sign-off) so the attention judge did not measure a rule the
agent was never told.

## Findings

**Cost and time.**

| | Agent run 4 | run 5 | run 6 | Pipeline 361 | 362 | 363 | 364 |
|---|---|---|---|---|---|---|---|
| LLM cost | $0.37 | $0.44 | $0.32 | $0.035 for the whole run | compose $0.017 | $0.013 | $0.020 |
| Wall time | 79 s | 105 s | 73 s | compose 61 s | compose 398 s | 162 s | 140 s |
| Words (target 1500) | 1538 | 1564 | 1487 | 2528 | 2215 | 2633 | 2548 |

The Sonnet agent's LLM cost is about ten times the pipeline's per episode, about
$11 a month at one episode a day. None of the six agent runs used web search.
Scoring in the pipeline runs spread over the day as articles arrive, so only
compose time compares; the agent was not slower.

**Attention score** (ScriptJudge replica): agent 0.875, 0.889, 0.900 (mean
0.888); pipeline 0.872, 0.750, 0.939, 0.833 (mean 0.849). The two arms overlap;
the agent followed the brief's attention rules at least as well.

**Blind pairwise judgement**, 9 pairs, each judged in both orders, 18 verdicts:

| criterion | pipeline | agent | tie |
|---|---|---|---|
| overall | 16 | 2 | 0 |
| news selection | 15 | 3 | 0 |
| depth | 16 | 2 | 0 |
| listenability | 12 | 6 | 0 |
| avoiding repeats | 8 | 8 | 2 |

The judge's reasons name the same pattern every time: the pipeline script covers
more stories that matter to engineers (Roblox's review agent, the HDCP key
extraction, the METR trend, the NVIDIA and Hugging Face deal) and says more about
what each means; the agent script is tighter and more conversational.

**Selection is unstable across agent runs.** The three clean runs used 19, 27 and
22 articles; only 8 were common to all three, 39 appeared in at least one, and
between 4 and 8 per run were articles the pipeline's scorer had placed below the
relevance threshold. One run skipped nothing as already covered, another five.

**Confounds.**

- Length. Every pipeline script overshot the 1500-word target by 50 to 75
  percent, the agent kept to it, and "covers more stories" and "more depth" both
  reward length. The depth and selection margins are partly this. The pipeline
  not honouring its own target is a finding in itself.
- The judge is Claude, and the agent is Claude. Self-preference would favour the
  agent, so it does not explain the pipeline's margin.
- One article set, three agent runs, one podcast.
- A first round of three agent runs carried a wrong episode date from the input;
  one of its verdicts favoured the agent on that wrong date. That round is
  excluded; its six verdicts went 4 to 2 for the pipeline.

**Haiku instead of Sonnet.** Three more agent runs on the same input with
Claude Haiku 5.5 cost $0.18, $0.29 and $0.19 and took 203 to 264 s, longer than
Sonnet. Attention scores 0.762, 0.976, 0.697 (mean 0.812). In 9 pairs against the
same pipeline scripts, judged both ways, the pipeline won all 18 overall
verdicts, and all 18 on depth and listenability. One Haiku run wrote line
positions instead of article ids in `selection.json` and another wrote the ids as
strings; the two with real ids shared 13 of 47 articles.

**Model asymmetry.** The agent wrote with a frontier model (Sonnet) against the
pipeline's low-cost DeepSeek Flash, which plans each script with medium-effort
reasoning. The asymmetry favours the agent on quality, so it does not explain
the pipeline's margin; with Haiku the margin grew to 18 of 18. On cost it works
the other way: most of the roughly tenfold gap is the per-token price of the
agent's model, and this run did not separate that from the context the agent
re-reads on every turn.

**Opus as the agent, and a judge from neither side.** Three agent runs with
Claude Opus 5.5 cost $0.56 to $0.77 and took 70 to 85 s; attention 0.944, 0.912,
0.875 (mean 0.910). Every pair of every agent model was then judged a second time
by `openai/gpt-6.3-astra` through OpenRouter (reasoning low, no temperature, no
quantization floor), both orders. Pipeline wins of the 18 overall verdicts:

| agent model | Opus judge | GPT judge |
|---|---|---|
| Haiku 5.5 | 18 | 18 |
| Sonnet 5.5 | 16 | 11 |
| Opus 5.5 | 16 | 11 |

The judges agree on where the difference lies. With Opus writing, the pipeline
won news selection (Opus judge 16 with 2 ties, GPT judge 14 to 4) and depth (17
to 1, 14 to 4), and the agent won listenability (14 to 4, 18 to 0). Avoiding
repeats was mostly a tie. The GPT judge narrows the margin against the stronger
agent models but does not reverse it.

## Arm B' (skills, no tools)

Sonnet scored, deduplicated and composed in context from the pipeline's prompts.
Scoring was lossy: bodies cut at 1,500 characters, correlation with the pipeline's
scores 0.76 to 0.86 against 0.96 for the tool scorer, 15 to 39 percent exact
matches, and in one run 423 of 571 articles got a 2. It used 38 to 40 articles and
8 to 11 stories in 1,423 to 1,587 words ("skims many items" in 10 of 18 reasons).
The Opus judge gave the agent 0 of 18 overall, 0 of 18 on news selection and depth,
5 of 18 on listenability. Cost $1.39 to $1.58 a run (the two later runs report only
the last segment, so a lower bound), 306 to 1,229 s, selection overlap between
runs 22 articles of a union of 61. Instructions alone do not replace deterministic
tools.

## Arm B (tools, thin instructions)

The tool scorer matched the pipeline's (correlation 0.96, 22 or 23 of the
pipeline's 23 articles eligible). The agent still used only 8, 12 and 6 articles
(5, 7 and 4 of the pipeline's 17 stories) because the first compose gave 2,700 to
3,100 words from 40 articles and Claude cut the plan to approach 1,500. The
threshold was 5, not the podcast's 7, and dedup had no history block. Overall
verdicts for the agent: Opus judge 0 of 18, GPT judge 1 of 18; news selection 0
and 1 of 18, depth 2 and 9 of 18 (the cut traded breadth for depth). Selection
overlap between runs: 3 articles in all three, 16 in the union. Cost $0.25 to
$0.29, 403 to 1,106 s, 597 lines of custom code. A vague instruction lets the
harness make editorial decisions, and it made them differently in each run.

## Arm B v2 (fair setup)

| | run 1 | run 2 | run 3 |
|---|---|---|---|
| Words (pipeline 2,215 to 2,633) | 2,317 | 2,316 | 2,361 |
| Articles used (pipeline 23) | 24 | 23 | 19 |
| Overlap with episode 361's 23 | 19 | 19 | 14 |
| Eligible at threshold 7 | 64 | 60 | 57 |
| Cost (Claude plus tools) | $0.146 | $0.177 | $0.155 |
| Wall time | 189 s | 171 s | 178 s |
| Attention | 0.872 | 0.944 | 0.639 |

Selection was stable: 18 articles in all three runs, 26 in the union, 14 in all
three and in episode 361. The pipeline's LLM cost for the episode is about $0.03,
plus $0.03 research. Custom code: 639 lines of Python tools plus instructions and
TTS guidelines, 684 in all.

Overall verdicts, agent/pipeline/tie: Opus 4/14/0, Opus told the word counts
3/15/0, GPT 2/16/0. Per criterion (Opus, GPT): news selection 3/13/2 and 0/18/0,
depth 7/11/0 and 6/12/0, listenability 3/15/0 and 8/10/0. Stating the word counts
to the judge changed little.

**Gate check.** The pipeline's gate excluded one candidate (a product-duet
announcement) in episode 361; the v2 gate excluded nothing in any run. Cause: the
pipeline ran episode 361 at 15:00 with `typesafe/jev-1.13`, and the default gate
model changed to `liquid/d1.3-ultra` the same day (commit 84f800d). Replaying the
episode's 79 candidates, jev-1.13 gave that candidate covered 0.96 and new
development 0.34 (excluded), d1.3-ultra 0.79 and 0.56 (kept as a follow-up). v2's
own candidates under jev-1.13 excluded it in all three runs and nothing else. It
is a model-version difference, not a tool bug; request shape, question text,
covered topics, chunking and thresholds match the app's. Episode 361 also used
`deepseek-v4.1-flash-1017` for filter, dedup and compose, the tools -1214.

## Control: compose only, with the pipeline's own selection

With identical articles, clusters and follow-up lines the agent only called the
compose tool, once. The pipeline still won:

| overall, agent/pipeline/tie | Opus judge | GPT judge |
|---|---|---|
| compose -1214 | 2/16/0 | 6/12/0 |
| compose -1017 (episode 361's model) | 2/16/0 | 7/11/0 |

News selection was mostly a tie, as expected. Listenability went to the pipeline
in 16 to 18 of 18 in every variant, so neither selection nor model version
explains it. Depth under the GPT judge went to the agent 13 of 18 with -1017.
Words ranged 1,691 to 2,687 and attention 0.71 to 0.82 for the same prompt, so
sampling variance is large.

The tool's compose step is not a complete port. Episode 361's compose prompt is
not stored (the cache keeps a hash and the response), nor are the research
snippets or the past-episode matches, so they cannot be replayed. The app adds
research snippets (15 sources on 3 topics for episode 361), deep-dive guidance and
the PREVIOUSLY COVERED and FOCUS EPISODE MATCHES blocks; the tool has none of
them. That is the only substantive prompt difference found and a likely, unproven
cause of the listenability gap. Retries, the cache and the graph's write,
validate, reject loop differ in form only; temperature 0.95, token limit,
reasoning effort, provider floor, subtopic plan and sponsor block match.

## Why the pipeline won in arms B' and B (cause analysis)

Estimates from correlations and natural experiments, not ablations.

| cause | evidence | strength |
|---|---|---|
| Length and breadth (pipeline 2,200 to 2,600 words and 17 stories, agents about 1,500 words and 5 to 10 stories) | judges cite depth in 130 of 162 reasons and thin lists in 85 | weak to moderate: confounded; one B run at 2,405 words still lost 11 of 12 |
| Threshold 5 instead of 7, no history block | 22 to 41 percent of agent-used articles score below 7 in the pipeline | moderate |
| Orchestration decisions (cutting to 6 to 12 articles, keeping low-score items) | GPT news wins 1 of 18 in B against 23 of 54 in earlier arms | moderate for direction |
| Research | 23 of 23 sampled claims in episode 361 trace to the input articles | strong that it adds no facts here; framing untested |
| Scorer | correlation 0.96 in B | strong: not the cause |

Position bias: the GPT judge favoured the second slot already in arm A (pipeline
8 of 9 as second, 3 to 4 of 9 as first). In B v2 the pipeline won 9 of 9 overall as
second slot under both judges and 5 to 7 of 9 as first. Every result is judged in
both orders.

## Conclusions

- **Verdict: H1 neither rejected nor confirmed.** The harness itself showed no
  measurable effect; equal quality is not shown because the compose port is
  incomplete.
- **A general-purpose agent can do it: yes.** With a one-page brief and no code it
  produced a well-formed interview script in under two minutes, in the right tag
  format, at the target length, with the attention devices in place.
- **The harness is not the difference.** Arm B v2 runs Claude Code on 684 lines of
  custom code, picks nearly the pipeline's articles (overlap 14 to 19 of 23),
  is stable between runs (18 articles common to all three) and finishes in about
  three minutes for under $0.18. The remaining gap sits in the compose step.
- **Quality sits in tools and context, as claimed, and vague instructions cost
  it.** Without tools (B') or with a thin instruction (B) the agent lost 18 of 18
  (Opus) because it scored loosely or cut the plan to 6 to 12 articles itself, and
  varied per run. With production config and a firm instruction the margin fell
  to 14 to 16 of 18 for the pipeline.
- **Equality is not shown.** The pipeline still won 14 to 16 of 18 (v2) and 11 to
  16 of 18 (control) with the same selection, mainly on listenability. The compose
  port lacks research snippets and previously-covered context, which are not
  stored and cannot be replayed, so a complete port is untested.
- **Arm A, earlier result.** Against Sonnet and Opus with no domain logic the
  pipeline won 16 of 18 (Claude judge) and 11 of 18 (GPT judge), against Haiku 18
  of 18 with either, at a fifth to a twentieth of the LLM cost, with the pipeline's
  longer scripts inflating the depth and selection margins. The agent won
  listenability with Opus as writer.
- **Practical reading.** The development saving is real because the loop, context
  handling and retries are generic; the domain tools and context still have to be
  built.
- Limits: one news day, three runs per variant, LLM judges only (position, family
  and length bias), a workflow task (workflow generation by the harness untested), an incomplete compose port, and an
  orchestrator (Sonnet) that differs from the tool model (DeepSeek).
- Open: rerun on two or three new news days, simultaneous with the pipeline, with
  research and history in the compose tool; a blind listening test with people.

See [[spring-ai-agent-graph-vs-pipeline-runner]] for why the pipeline runs as a
graph rather than plain code or one agent.
