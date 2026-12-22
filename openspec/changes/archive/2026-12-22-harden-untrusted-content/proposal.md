# Proposal

## Why

A code review of how fetched content flows through the application proved several gaps (see `knowledge/security/attack-catalogue.md`, rows J1, H1 to H4, O1, M2, M6 and J9). A feed or web page can make the fetchers request internal addresses, hide text from a human reader that still reaches the LLM prompts, smuggle invisible Unicode instructions, place a `javascript:` link in the published `sources.html`, and plant unbounded labels or search queries through LLM output.

## What Changes

- Every outbound fetch of a source URL, a feed entry link or a redirect target is checked: only `http` and `https`, and no loopback, private, link-local, carrier-grade NAT, multicast, reserved or unspecified address (IPv4 and IPv6, including NAT64 and 6to4). Redirects are followed by the application so each hop is checked.
- Source URL validation no longer returns the raw connection error to the caller.
- Text extraction drops hidden elements (`display:none`, `visibility:hidden`, `hidden`, `aria-hidden="true"`, `noscript`, `template`), for web pages, deep-fetched articles and feed bodies.
- Every fetched post is sanitised before it is stored: invisible Unicode (tag characters, zero-width except the joiners, bidi controls) and control characters are removed, text is NFKC-normalised, title, author and URL become single-line and length-capped, and the body is capped at a configurable length.
- `sources.html` links only `http` and `https` URLs; any other article URL renders as plain text.
- Covered-topic labels parsed from LLM output are single-line, length-capped and count-capped before they are stored.
- A feed response larger than a configurable maximum fails while it is read.
- Web search results are cleaned and capped before they reach the research agent or the compose prompt.
- Research agent search queries are single-line and length-capped before they reach the search provider.

## Capabilities

### New Capabilities
- `untrusted-content-hardening`: how the application treats content and URLs that third parties control, from fetch to storage to published output.

### Modified Capabilities

## Impact

- Code: `source/` (fetchers, `ContentExtractor`, `SourceService`, `SourcePoller`, `PollFailure`), `podcast/EpisodeSourcesGenerator`, `llm/CoveredTopicsExtractor`, `agent/WebSearchTool`, `config/AppProperties`, `application.yaml`.
- Behaviour: a source whose URL resolves to a local or private address can no longer be added or polled. Article bodies longer than the cap are truncated. Posts already stored are not rewritten.
- No API, schema or dependency changes.
