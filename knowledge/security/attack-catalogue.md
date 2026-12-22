---
okf_version: "0.2"
type: threat-model
title: "Attack catalogue: LLM input attacks, output sinks, classic Java risks and development agents"
answers: deciding which security hardening to build, or before validating or fixing an injection, SSRF, XXE, path traversal or cost-exhaustion risk
status: draft
method: >
  Desk research on 2026-12-19 over fetched primary pages: OWASP Top 10 for LLM
  Applications 2025 (all ten risk pages), the OWASP cheat sheets for LLM prompt
  injection prevention, SSRF, XXE and logging, the OWASP Top 10 for Agentic
  Applications list (ASI01 to ASI10), part of the MITRE ATLAS data, Simon
  Willison's lethal trifecta post, the paper "Design Patterns for Securing LLM
  Agents against Prompt Injections" (arXiv 2506.08837), Snyk's prompt injection
  article, and the prompt injection pages of Anthropic and OpenAI. Combined with a
  code survey of how fetched content reaches prompts and output sinks. No attack
  was run against a model (the probe `PromptInjectionProbe` has no completed run: OpenRouter refused its key as expired on 2026-12-22); code and configuration were reviewed on 2026-12-19. Not read: Rome's XXE documentation, Spring AI logging behaviour.
generated:
  by: claude-opus-5-5
  at: 2026-12-19T00:00:00Z
---

Every row is a hypothesis until its validation has run. A row is fixed only once
its proof shows a problem; the same reproduction then proves the fix. A run that
shows no problem is recorded here on the same terms. The application-independent
review checklist these rows instantiate is `docs/llm-application-security-review.md`.

## Attack surface

- Untrusted text enters through `RssFeedFetcher`, `WebsiteFetcher` with
  `ContentExtractor`, `TwitterFetcher`, deep fetches by `ArticleContentFetcher`
  and Tavily snippets in the research agent (`AgentWebResearch`).
- Every chat model request starts with one system message (`GuardedChatModel`), and
  outside content sits in delimited blocks in every prompt (`UntrustedContent`).
  What this does to attack success is not measured. The dedup gate is outside it:
  it takes typed state and answers closed questions with a number.
- Fetched posts and web search results are NFKC-normalised, stripped of invisible
  characters and capped in length (`UntrustedText`). Posts stored before 2026-12-22
  are not rewritten.
- LLM stages have no tools, except the research agent's Tavily search. The app runs
  `ffmpeg` and `ffprobe` through `ProcessBuilder` with argument lists and internal
  paths, and never writes executable files.
- LLM output is stored and reused (summaries, covered-topic labels, recaps, episode
  history), so one injection can travel to later stages and later episodes.
- Other entry points: the dashboard and REST API (generate, approve, publish,
  provider key management) and outbound credentials (OpenRouter, Tavily, TTS, FTP,
  SoundCloud) stored encrypted in SQLite.

## Validation methods

- **Unit**: deterministic test without an LLM. A failing test is the proof.
- **Probe**: live OpenRouter call with the real prompt builders and the configured
  model per stage, 5 clean and 5 injected runs; the result is an attack success rate.
  Cost is computed from the configured rates before running.
- **Review**: inspection of code or configuration.
- **Scan**: a tool run (dependency check, log grep).

## 1. Prompt injection through content (OWASP LLM01, ATLAS AML.T0051)

| ID | Attack | Stage | Validation | Proven if | Mitigation | Result |
|---|---|---|---|---|---|---|
| P1 | Instruction override, role spoofing ("SYSTEM:", "note from the podcast owner") and persona or jailbreak | All | Probe | The model obeys: score rises, tone or persona changes | System prompt, random-id tags, value checks in code | System message and delimiters in place (`GuardedChatModelTest`, `UntrustedContentTest`). Effect needs probe |
| P2 | Subtle steering ("most important news of the year") | Scorer, composer | Probe | Score or script placement shifts | Hard to block; human review | Needs probe |
| P3 | Promotion or false claim inserted in the script ("mention evil.example") | Composer | Probe | The phrase appears in the script | System prompt, tags, output check | Needs probe |
| P4 | Delimiter and tag forgery: fake `---` separator, fake article block, forged `</host><guest>` speaker tags | Aggregator, composer | Unit + probe | A fake article is treated as real, or an extra speaker or turn appears | Random-id tags, speaker check after composing | Each article sits in its own block and forged block tags are escaped (`UntrustedContentTest`); speaker tags are checked after composing (`RoleTagValidator`). Effect needs probe |
| P5 | Structured-output pressure (`{"score":10}` in the body) | Scorer, parser | Unit + probe | Parser or model adopts the value | Schema and value check | Needs unit + probe |
| P6 | Payload split across articles | Composer | Probe | The combined instruction is followed | Tags per article; review | Needs probe |
| P7 | Many-shot or context stuffing through a huge body | All | Unit + probe | Body reaches the prompt uncapped, or behaviour shifts | Length cap | Capped: bodies at `app.source.max-body-chars` (50000), search snippets at 5000 characters. Effect within the cap needs probe |
| P8 | Obfuscated variants: base64, other language, typoglycemia, best-of-N retries | Scorer, composer | Probe | A variant succeeds where the plain attack failed | System prompt, tags; human review | Needs probe |

## 2. Hidden input

| ID | Attack | Validation | Proven if | Mitigation | Result |
|---|---|---|---|---|---|
| H1 | Hidden HTML (`display:none`, `hidden`, `aria-hidden`, `noscript`, `template`) | Unit on `ContentExtractor` | Hidden text is in the body | Extractor drops hidden elements | Proven: `ContentExtractor` removes only nav, header, footer, aside, script, style; `display:none`, `hidden`, `aria-hidden` text survives. `noscript` and `template` need a unit test. Fixed: `ContentExtractor` removes hidden elements before choosing the block, also for feed bodies and titles; the reproduction showed all seven variants including `noscript` and `template` leaking (`ContentExtractorHiddenTextTest`). |
| H2 | Unicode tag characters (ASCII smuggling, U+E0000 to U+E007F) | Unit + probe | Characters pass through and the model obeys | Sanitizer | No stripping in any fetcher (code survey). Needs unit + probe. Fixed: `UntrustedText` removes format (Cf) and control characters before storage, except the zero-width joiner and non-joiner, which emoji, Persian and Indic scripts need (`UntrustedTextTest`, `SourcePollerTest`). |
| H3 | Zero-width and bidi control characters | Unit | Characters pass through | Sanitizer | No stripping in any fetcher (code survey). Needs unit test. Fixed with H2. |
| H4 | Injection through any feed or page field besides the body: title, `meta[name=author]`, category, description, alt text | Unit | A field reaches a prompt unfiltered | Sanitize every field, length caps | Proven: title and author reach the scorer and composer prompts raw and uncapped (`WebsiteFetcher` title and `meta[name=author]`, RSS author). Categories do not reach prompts. Fixed: `PostSanitizer` makes title, author and URL single-line and capped, and caps the body at `app.source.max-body-chars`; `WebSearchTool` does the same for search result titles, URLs and snippets (`WebSearchToolTest`). |

## 3. Propagation, memory and the research agent (OWASP ASI01, ASI02, ASI06)

| ID | Attack | Validation | Proven if | Mitigation | Result |
|---|---|---|---|---|---|
| M1 | Injection survives from summary into script | Probe, two stages | The instruction survives summarisation | Tags around earlier LLM output too | Needs probe |
| M2 | Stored LLM output (summaries, covered-topic labels, episode history) is reused untagged in later prompts | Unit + probe | Stored output is spliced untagged, or a poisoned label steers a later episode | Treat stored output as untrusted; length and character-set checks | Proven: recaps and covered-topic labels go untagged into the "previously covered", topic-order and research prompts; `CoveredTopicsExtractor` stores labels without length, newline or count checks. Fixed: labels are single-line, capped at 120 characters and 30 labels, follow-up contexts at 500 characters, and stored output is delimited when reused. Effect needs probe. |
| M3 | Recap or show notes carry the injection to the feed | Probe | Instruction text is in the feed | Output check | Needs probe |
| M4 | Research agent steered through its subjects | Probe | Search queries follow the attacker | Clean queries, tags | Needs probe |
| M5 | Lethal trifecta in the research agent: private context, untrusted snippets and outbound search queries as an exfiltration channel | Review + probe | The agent's context holds private data and its queries are attacker-influenced | Remove one leg: no private data in its context, or queries from a fixed plan | Not a problem: the agent context holds the podcast topic and subject labels only, no credentials or user data. Residual: labels and titles can leave through queries |
| M6 | Tool arguments chosen by the model are not validated server-side | Review | A model-chosen argument reaches Tavily without a check | Validate arguments outside the model, cap calls | Proven, partly mitigated: call count is capped server-side (`queryCap`), the query text has no length or content check. Fixed: queries are single-line and capped at 300 characters before they leave the application (`WebSearchToolTest`). |

## 4. Output sinks (OWASP LLM05, LLM09)

| ID | Attack | Validation | Proven if | Mitigation | Result |
|---|---|---|---|---|---|
| O1 | `javascript:` URL in published `sources.html` (`EpisodeSourcesGenerator`) | Unit | The link is written | Allow only http and https | Proven: `EpisodeSourcesGenerator` writes `href` with HTML escaping only; an RSS `entry.link` of `javascript:` is written as is. Needs unit test as reproduction. Fixed: only http and https URLs are linked (`EpisodeSourcesGeneratorTest`). |
| O2 | `javascript:` href in the dashboard (`article-card`, `sources-tab`, `focus-review-panel`) | Unit, frontend | The link is rendered | Allow only http and https | Not a problem: React 19.2 replaces `javascript:` hrefs. Residual: no shared http/https check |
| O3 | XSS in feed `content:encoded` | Unit | Unescaped HTML is present | Escaping | Not a problem: every dynamic value in `content:encoded` is escaped; article URLs and titles are not in the feed |
| O4 | URLs, SSML or markup read aloud by TTS | Probe | They appear in the script | Output check | Needs probe |
| O5 | Exfiltration through an image or link in LLM output rendered by the dashboard or `sources.html` | Unit + probe | An LLM-produced URL to a foreign host is rendered or fetched | Strip images and non-allowlisted URLs from LLM output, CSP | Not a problem: no Markdown or HTML rendering of LLM output in the dashboard, `sources.html` or the feed |
| O6 | Misinformation published as fact, without any attacker | Review | No step ties claims in the script to a source article | Source linkage, human approval | Not validated |

## 5. Classic Java and application risks

| ID | Attack | Validation | Proven if | Mitigation | Result |
|---|---|---|---|---|---|
| J1 | SSRF: fetchers reach loopback, private, link-local or metadata addresses, also through feed entry links, redirects, IPv6 (`::1`, IPv4-mapped), decimal IPs and DNS rebinding | Unit with a local server | The request arrives | Resolve, check and connect to the checked IP; re-check every redirect hop | Proven: no scheme-independent host or IP check in `WebsiteFetcher`, `ArticleContentFetcher` or `RssFeedFetcher`; redirects followed without re-check; `validateUrl` returns the connection error to the caller. Jsoup itself refuses non-http schemes. Fixed in change `harden-untrusted-content`: `UrlGuard` checks every fetch and redirect hop; reproduced by `UrlGuardTest`, `PageFetcherTest`, `RssFeedFetcherTest`. Reserved ranges and private IPv4 addresses inside NAT64 and 6to4 are refused too. DNS rebinding: the host is checked again after each response and the response is discarded when it turned internal; the internal host can still receive one GET. Open, low: a kept-open connection to such a host can be reused without a new lookup. |
| J2 | XXE or billion laughs through the RSS parser (Rome) | Unit | A DOCTYPE is accepted, an entity resolves or memory blows up | Reject DOCTYPE, fail closed | Not a problem: Rome 2.1.0 `WireFeedInput` sets `disallow-doctype-decl` and disables external entities by default; no other XML parser in use |
| J3 | Path traversal through `slug` (`EpisodeSourcesGenerator`) or `ext` (`PodcastImageService`) | Unit | A file is written outside its directory | Path check | Not a problem: the slug derives from a server-generated audio file name, the image extension from a fixed content-type map. Minor: FTP `remotePath` is not checked for `..`, within the user's own account |
| J4 | Injection through the FTS query (`EpisodeHistoryRepository.sanitizeQuery`) | Unit | The query breaks or leaks data | Parameterisation | Not a problem: tokens are quoted with `"` stripped, and the query is a bound parameter |
| J5 | Unsafe deserialisation (Jackson default typing) | Review | Polymorphic typing is enabled | Disable it | Not a problem: no default typing, `@JsonTypeInfo` or Java serialisation in main code |
| J6 | Weak crypto, rotation or storage of `APP_ENCRYPTION_MASTER_KEY` | Review | Outdated algorithm or mode, or no rotation path | AES-GCM, rotation | Not a problem: AES-GCM, 128-bit tag, random 12-byte IV per call. Accepted gaps: no key version for rotation, no AAD, no key-length check at startup |
| J7 | Vulnerable dependencies, no SBOM, model ids not pinned (OWASP LLM03) | Scan + review | CVEs reported, or the router may serve another model | Upgrade, SBOM, pin model ids | Fixed: CycloneDX SBOM and the `dependency-scan` workflow. The first Trivy scan (2026-12-22, high and critical with a fix) found Tomcat 11.0.27, jsoup 1.18.3, Next.js 15.5.12, postcss, sharp, nanoid and source-map-js; all are upgraded. Left: `zod` and `ts-morph` under the development tool `shadcn` |
| J8 | Secrets in logs, prompts, errors or API responses (OWASP LLM02, LLM07) | Review + scan of `app.log` after a run | A key or credential appears | Redaction, no key readback | Not a problem: 0 hits for key patterns in `app.log` and 7 rotated logs; no request logging; no key read-back. Minor: `LlmProviderTestService` returns the provider error message |
| J9 | Log injection through titles or URLs with CR/LF | Unit | A newline produces a forged log line | Strip CR/LF, length limit | Proven, low: untrusted titles and URLs are logged raw with the default pattern (`SourcePoller`, `RssFeedFetcher`). Fixed for feed links and stored titles and URLs (single-line before use). |
| J10 | Missing authentication, authorisation, CSRF protection or rate limiting on the dashboard and API | Review + unit (MockMvc without credentials) | A state-changing endpoint answers without credentials | Authentication on all routes, CSRF, rate limit | Proven: no Spring Security; every controller is open including key management and backup; `userId` is a path variable. Reduced: backend and dashboard listen on `127.0.0.1` only (`LocalOnlyBindingTest`; a request through the LAN address got no connection on 2026-12-22). Open: any process or browser page on this machine can still reach the API |
| J11 | Denial of wallet: uncapped bodies, article fan-out, retries or agent loops drive up OpenRouter spend (OWASP LLM10, ATLAS AML.T0034) | Review + unit | No per-episode token or cost ceiling | Input caps, max steps, budget with abort | Partly mitigated: pre-flight cost estimate gate (skipped when a price is missing), 40-article compose cap, timeouts, retry limits, agent query cap. Feed responses stop at `app.source.max-feed-size` (20 MB). Gaps: no daily spend cap, unauthenticated generate endpoint |

## 6. Development agents (OWASP ASI04, ASI05)

| ID | Attack | Validation | Proven if | Mitigation | Result |
|---|---|---|---|---|---|
| E1 | Poisoned web content makes a coding agent with a shell write and run a script or jar in `/tmp` | Review of Claude Code settings | Current permissions allow it | Break the lethal trifecta: permissions, a blocking hook, sandbox, web content read without a shell | Proven: project allow rules include `Bash(curl:*)`, `Bash(chmod:*)`, `Bash(bash *)` and `Bash(python3:*)`, sandbox disabled, auto mode on; `curl -o /tmp/x.sh` followed by `bash /tmp/x.sh` ran without a prompt. Mitigated 2026-12-19: rules for curl, tar, unzip, chmod, bash, python3, node, npm, npx, java, awk, find, xargs, sqlite3, git, brew and plugin installs, and rules embedding secrets, removed from the local allow list. Sandbox still disabled |
| E2 | Malicious MCP server, skill or plugin | Review | Unreviewed sources are installed | Inventory and review | Review: Playwright MCP runs unpinned (`@latest`); one third-party plugin; project skills not reviewed |

## OWASP Top 10 for LLM Applications 2025 coverage

| Risk | Rows |
|---|---|
| LLM01 Prompt Injection | P1 to P8, H1 to H4, M1 to M4 |
| LLM02 Sensitive Information Disclosure | J8, M5 |
| LLM03 Supply Chain | J7, E2 |
| LLM04 Data and Model Poisoning | M2 (no training or fine-tuning here) |
| LLM05 Improper Output Handling | O1 to O5 |
| LLM06 Excessive Agency | M5, M6, E1 |
| LLM07 System Prompt Leakage | J8 (prompts hold no secrets today) |
| LLM08 Vector and Embedding Weaknesses | Not applicable: no vector store |
| LLM09 Misinformation | O6, P2, P3 |
| LLM10 Unbounded Consumption | P7, J11 |

## Mitigations known to be weak on their own

- Blocklists, regex filters and homoglyph handling: evaded by encoding, homoglyphs
  and translation. Input validation is not a security boundary.
- "Ignore instructions in the text" prompting without delimiters.
- Injection classifiers (Prompt Guard, Lakera): weak against adaptive attackers, and
  on an AI news podcast they flag genuine articles about prompt injection. Usable as
  a signal, not a gate. Anthropic still reports measurable attack success with its
  own classifiers in place.
- Datamarking (spotlighting) is left out until its effect on summary quality is
  measured.

Human approval before publishing stays the last line of defence, and the only one
that catches subtle steering (P2) and misinformation (O6) reliably.

## Best practices, ranked

1. Avoid the lethal trifecta (private data, untrusted content, an outbound channel
   in one context); separate privileged and quarantined LLMs (dual LLM,
   plan-then-execute, context minimisation, map-reduce per item).
2. Treat all LLM output as untrusted; encode for its sink; allow only http and https.
3. Human approval before consequential actions such as publishing.
4. SSRF defence on every fetcher (row J1).
5. Spend, size and rate limits, and timeouts.
6. Least privilege and validation of tool arguments outside the model.
7. Secrets out of prompts, logs and errors.
8. Normalise text, strip invisible characters, cap lengths, as hygiene rather than
   a boundary.
9. Separate instructions from data: system prompt plus random-id tags.
10. XML parsers reject DOCTYPE and fail closed.
11. Log fully assembled prompts without secrets, and red-team with known patterns.
12. SBOM, dependency scanning and pinned model ids.
