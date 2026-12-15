---
okf_version: "0.2"
type: index
title: Experiments
status: stable
generated:
  by: claude-opus-5
  at: 2026-09-15T00:00:00Z
---

# Experiments

A result kept here is only usable if its conditions are kept with it: what
varied, what was held fixed (at least the episode date and the prompt variety
selection), how many runs were made, how many of those reached the model rather
than the LLM cache, and whether the cache was bypassed. A result without them is
indistinguishable from a single cached sample replayed.

Negative results are recorded on the same terms as positive ones.

- [Structural baseline over the 18 most recent episodes](structure-baseline-2026-09.md)  
  Read when asking whether an episode's length or turn structure is anomalous, or setting a structural threshold.
- [Episode 208 against 209, an observation rather than an experiment](episode-208-vs-209.md)  
  Read when about to cite the 208 against 209 numbers as evidence for anything.
- [The judge's anchors match the hand audit of episode 209](judge-calibration-episode-209.md)  
  Read when deciding how far to trust a ScriptJudge score before changing a prompt rule on it.
- [The judged baseline over the archive](judged-baseline-2026-09.md)  
  Read when choosing a threshold for a script quality gate, or asking whether an episode scores better than history.
- [Repeating a prompt variant needs an explicit cache bypass](evaluation-run-cache-bypass.md)  
  Read when setting up an eval or ablation run, or getting suspiciously identical output across runs meant to be independent.
- [Removing CURIOSITY HOOKS cuts the cheap promises, not the real ones](curiosity-hooks-ablation.md)  
  Read when deciding whether to remove or keep the CURIOSITY HOOKS bullet, or wondering why the judged score does not move when a prompt rule does.
- [Structured output fixes the speaker tags and breaks the length](structured-output-for-scripts.md)  
  Read when considering JSON output for the compose stage, or chasing mismatched speaker tags.
- [Compose spends most of its output budget on reasoning, and default routing served it from a slower DeepInfra endpoint on episodes 220-228](compose-reasoning-and-routing-2026-09.md)  
  Read when deciding whether to lower compose reasoning effort, add throughput-based OpenRouter provider routing, or diagnosing why a compose call ran long or cost more than expected.
- [Compose reasoning effort, throughput routing and GPT-6 Luna on one article set](pipeline-experiments-2026-09.md)  
  Read when choosing compose's reasoning effort, provider sort or model.
- [Scripts rarely repeat covered stories, and often ignore the FOLLOW-UP header they were given](history-accuracy-audit-2026-09.md)  
  Read when considering a richer episode-history store to improve scripts, or asking why a continuation story aired as fresh news.
- [Scoring a source costs cents a month, so pruning sources is about noise and not about money](source-yield-2026-09.md)  
  Read when deciding whether to disable or narrow a source, or whether a source's LLM cost justifies removing it.
- [A focus episode steered by an external briefing, episode 285](focus-episode-from-external-briefing.md)  
  Read when producing a focus episode from a written briefing or an outside script, or finding unrelated window articles in a focus episode's script.
- [A newsworthiness rubric cuts paper-heavy scoring only together with a threshold of 7](newsworthiness-rubric-episode-299.md)  
  Read when deciding whether to change the relevance-scoring prompt or a podcast's relevance threshold, or asking why the scoring prompt rates listener interest and caps framework papers.
- [Episode 302, the first script composed with the stakes-first rules, drops the arXiv papers and asks so-what questions](compose-stakes-first-episode-302.md)  
  Read when judging whether the stakes-first compose rules and the newsworthiness rubric made episodes less boring and technical, or asking why renaming subtopics sent scored articles into "Other".
- [Episode 303 keeps the stakes-first strengths, but its rapid-fire repeated four of six stories and stacked numbers](compose-stakes-first-episode-303.md)  
  Read when judging how the stakes-first compose rules held up on a second episode, diagnosing a rapid-fire segment that retells stories already told, or a script that stacks numbers despite the numbers-for-the-ear rule.
- [The Spring AI Agent graph pipeline matches the old PipelineRunner on quality, adds resume, and costs about 620 more lines of main code](spring-ai-agent-graph-vs-pipeline-runner.md)  
  Read when asking why the production pipeline runs as a Spring AI Agent graph rather than plain code or one general-purpose agent, what the migration measured and cost in code, or what the framework replaces and what it leaves to us.
- [A general-purpose harness is not what separates an agent from the pipeline: with the pipeline's tools, config and even its exact selection, the pipeline still wins most blind comparisons, on how the script is written](general-purpose-agent-vs-pipeline.md)  
  Read when someone claims agents should be built on a generic harness such as Claude Code because quality sits in tools and context, or asks what a general-purpose agent, with or without our tools, costs, produces and misses compared with the episode pipeline, or why the dedup gate excluded nothing in an agent run.
