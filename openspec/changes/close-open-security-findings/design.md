# Design

## Decisions

- **One wrapper adds the system message.** `ChatClientFactory` returns every model inside `GuardedChatModel`, outside the cache, so the message is part of the cache key. A caller's own system message follows it.
- **The block id is a hash of the content.** A random id per call would change every prompt and stop the LLM cache from ever hitting. Content cannot contain the hash of itself, so it cannot close its own block. Forged tags are escaped as well, in any case and with joiners or separators worked into them.
- **Annotations of the pipeline stay outside the blocks.** Article numbers, `[subtopic: ...]` and `[FOLLOW-UP: ...]` are instructions the prompt relies on. The follow-up text comes from a model, so it is held to one line of 500 characters.
- **DNS is checked again after the response.** The JVM caches a DNS answer for 30 seconds and both HTTP clients resolve through that cache, so the second check sees the address that was used. Alternative considered: a client with its own DNS resolver, rejected because it replaces the HTTP client of both fetchers for a window of milliseconds.
- **The decision model of the dedup gate is not covered.** It takes typed state and answers closed questions with a number, so there is no text answer to steer.

## Risks / Trade-offs

- [The effect on the model is not measured] → The probe needs a valid OpenRouter key; tasks 6.1 and 6.2 stay open until it has run.
- [Tags and the system message add tokens to every request] → About 40 tokens per block.
- [An internal host can still receive one GET through DNS rebinding] → Its response is discarded.
- [A kept-open connection to an internal host can be reused without a DNS lookup, so the second check sees a public address] → Open, low: it needs a won race of milliseconds first, and then a second fetch before the idle connection closes.
- [The CI scan skips development packages of the frontend] → They do not run in the dashboard. `npm audit` lists them.
- [Compose quality could shift, because the prompt changed] → Review the first episodes before publishing.
