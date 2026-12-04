# precompose-research Specification

## Purpose

Gathers the outside context and the prior coverage a script needs before compose runs, so the compose stage receives it in its prompt and completes in a single model call.

## Requirements

### Requirement: Research runs before compose on every compose path

Every compose path (generation, retry, regeneration, focus episode, feedback recompose and preview) SHALL run the research stage before the composer is called and SHALL pass its result to the compose prompt. The research subjects SHALL be the focus text of a focus episode followed by the episode's topic cluster titles; when there are none, the titles of the compose articles SHALL be used.

#### Scenario: Regular generation researches the dedup clusters
- **WHEN** a regular episode is composed after dedup produced the topic labels "OpenAI o5 launch" and "EU AI Act fines"
- **THEN** the research stage runs for those two subjects before the compose call

#### Scenario: Focus episode researches its focus
- **WHEN** a focus episode with focus "Claude Opus 5.5" is composed
- **THEN** "Claude Opus 5.5" is the first research subject

### Requirement: A research agent searches the web in a tool loop

When web search applies to the run, the research stage SHALL run an agent on the podcast's filter-stage model that receives the research subjects and a web search tool, and decides each next query from the results so far. The tool SHALL search at most N times, where N is 3 for a regular episode of a podcast with `deepDiveEnabled=true` and 5 for a focus episode, unless the run configuration sets its own cap; past the cap it SHALL search nothing and tell the model to answer. The agent SHALL stop after at most N + 2 model calls. Its model calls SHALL bypass the LLM cache, because a replayed tool loop issues no searches, and SHALL be recorded as LLM requests under the stage `research-agent`, attributed to the episode. A failing agent MUST NOT fail the episode: the sources found before the failure SHALL be kept.

#### Scenario: Searches stop at the cap
- **WHEN** a regular deep-dive episode's agent asks for a fourth search
- **THEN** no fourth search is made and the model is told to answer

#### Scenario: A failing agent keeps what it found
- **WHEN** the agent's model call fails after one search returned results
- **THEN** those results are the episode's research sources and the episode continues

#### Scenario: Agent calls are recorded under their own stage
- **WHEN** the agent runs for episode 230
- **THEN** its requests are recorded with stage `research-agent` and episode 230

### Requirement: Web search applies only when research is enabled

Web search SHALL run for a focus episode, and for a regular episode only when the podcast has `deepDiveEnabled=true`. When it does not apply, no research agent and no web search SHALL run.

#### Scenario: Regular podcast without deep dive
- **WHEN** a regular episode is composed for a podcast with `deepDiveEnabled=false`
- **THEN** no `research-agent` request and no Tavily search is made, and the prompt has no background research block

### Requirement: Web searches never fail the episode

Each search SHALL go through the cached Tavily search, at most 5 results each. A search that errors or times out SHALL contribute no results, SHALL tell the model it failed, and MUST NOT fail the episode. Each search counts as one research call for the episode's research cost.

#### Scenario: One search fails
- **WHEN** the agent searches three times and the second search times out
- **THEN** the results of the first and third are used, the model is told the second failed, and the episode's research calls are 3

### Requirement: Research sources are recorded per episode

Every result of the research stage's web searches SHALL be recorded against the episode being composed, with the query that found it, its title and URL, in result order. A new run of the research stage for an episode SHALL replace the episode's previously recorded sources. A run without an episode (a preview) SHALL record nothing.

#### Scenario: Retry does not duplicate sources
- **WHEN** an episode's compose is retried and the research stage runs again
- **THEN** the episode holds only the sources of the latest run

### Requirement: Past coverage is looked up up front

The research stage SHALL search the podcast's past episodes for each research subject, at most 5 subjects and 5 matches per subject, keeping each episode once, and SHALL carry for each match its date, topics, recap snippet and whether it was a focus episode. This lookup SHALL run for every episode, whether or not web search applies.

#### Scenario: Regular podcast still gets history
- **WHEN** a regular episode is composed for a podcast with `deepDiveEnabled=false` and a past episode matches a subject
- **THEN** the compose prompt contains a previously covered block listing that episode

### Requirement: Compose receives research in its prompt and uses no tools

The compose prompt SHALL contain a "Background research" block listing each web search result's title, URL and snippet when there are results, and a "Previously covered" block listing the past-episode matches when there are any. The compose call SHALL register no tools, so it completes in a single model request apart from speaker-tag validation retries. The prompt SHALL tell the model that the `[FOLLOW-UP: ...]` headers remain authoritative for what is new, that a history match is for framing and wording and not evidence the story was covered, that a focus-episode match is a continuation to build on, and that background research is attributed and used for the standout stories (full segments only when subtopics apply).

#### Scenario: No tool round
- **WHEN** any episode is composed
- **THEN** the compose request carries no tool definitions and the stage records one compose request

#### Scenario: Focus match framed as continuation
- **WHEN** a previously covered match is a focus episode
- **THEN** it is marked as a focus episode in the block and the prompt says to treat it as a continuation

### Requirement: Feedback recompose reruns research

A focus episode's feedback recompose SHALL run the research stage again. The agent's model calls are not cached, so they are charged again; a query the agent repeats SHALL be served from the Tavily cache.

#### Scenario: Recompose with feedback
- **WHEN** a reviewer submits feedback on a focus episode
- **THEN** the research agent runs again, and a query it searched before is a Tavily cache hit
