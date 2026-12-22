# Design

## Context

Fetchers use Jsoup (`WebsiteFetcher`, `ArticleContentFetcher`) and a `RestClient` over the JDK HTTP client (`RssFeedFetcher`). Both follow redirects themselves. `SourcePoller` is the single place where fetched posts are stored, for every source type. Existing fetcher tests run against local HTTP servers on `localhost`.

## Goals / Non-Goals

**Goals:**
- Deterministic defences, each with a test that fails before the change.
- One place per defence: one URL guard, one extraction rule, one sanitiser.

**Non-Goals:**
- Prompt-level defences (system prompt, delimiters): a separate change, measured with probes first.
- Rewriting posts already stored.
- Pinning the connection to the checked IP address (full DNS-rebinding defence).

## Decisions

- **`UrlGuard` component.** Parses the URL, requires `http` or `https` and a host, resolves all addresses and refuses the request when any address is loopback, site-local, link-local, any-local, multicast, carrier-grade NAT (100.64.0.0/10), unique-local IPv6 (fc00::/7), 0.0.0.0/8, 192.0.0.0/24, 198.18.0.0/15 or 240.0.0.0/4. For NAT64 and 6to4 addresses the embedded IPv4 address is checked, so public hosts stay reachable on an IPv6-only network. Java resolves IPv4-mapped IPv6 literals to `Inet4Address`, so those are covered by the IPv4 checks. It throws `BlockedUrlException`, a subclass of `IllegalArgumentException`, which `SourceService` already maps to a 422 with the exception's own safe message, and which `PollFailure.classify` maps to permanent. A property `app.source.allow-private-addresses` (default `false`) disables the address check; existing tests that use `localhost` servers set it. Alternative considered: a Jsoup or HTTP-client hook per library; rejected because the check would be duplicated.
- **Lenient URL parsing.** `java.net.URI` rejects unescaped spaces and non-ASCII characters that Jsoup accepted, so those characters are percent-encoded before a second parse, an international host is converted to its ASCII form, and a host `URI` does not accept (an underscore) is read from the authority.
- **Redirects followed by the application.** Jsoup runs with `followRedirects(false)` and `RssFeedFetcher` with `HttpClient.Redirect.NEVER`; a shared loop resolves `Location` against the current URL, refuses `https` to `http`, checks the next hop with `UrlGuard` and stops after 5 hops. Page fetching moves to one `PageFetcher` used by `WebsiteFetcher` and `ArticleContentFetcher`; it carries cookies across hops as Jsoup did.
- **Hidden elements removed in `ContentExtractor`.** Markup and inline-style forms only (`display:none`, `visibility:hidden`, `opacity:0`, `font-size:0`, `hidden`, `aria-hidden`, `noscript`, `template`); stylesheet rules, off-screen positioning and matching colours are not detected. Removed from the whole document before the block is chosen, so hidden text cannot decide which block wins. A new `visibleText(html)` applies the same rule to feed bodies and titles in `RssFeedFetcher`.
- **`UntrustedText` sanitiser applied in `SourcePoller`.** One point covers RSS, website, YouTube and X posts. Applied before the content hash, so the hash describes what is stored. Title, author and body are NFKC-normalised; the URL is not, because that would change it. Format and control characters go, except zero-width joiner and non-joiner (needed by Persian, Indic scripts and emoji), plus variation selectors other than U+FE0F and invisible fillers. A post whose title or URL is empty after cleaning, or whose URL exceeds 2048 characters, is dropped rather than stored with a cut URL. Limits: title 300, author 200 characters; body `app.source.max-body-chars`, default 50000. Feed entry links are made single-line in `RssFeedFetcher` before they are logged or fetched, which covers log injection there.
- **Scheme check at the `sources.html` sink.** The check sits where the link is written, so a URL stored before this change is also covered.
- **`ResponseSizeLimiter` on the feed client.** A request interceptor counts the bytes read and fails above `app.source.max-feed-size` (default 20 MB), so `Content-Length` is not trusted. Web pages are bounded by Jsoup's own 2 MB default.
- **Search results cleaned in `WebSearchTool`.** After the search cache, so cached results are covered too. Title 300, URL 2048, snippet 5000 characters.
- **Bounds on LLM-derived values at the parse or tool boundary.** `CoveredTopicsExtractor`: single line, 120 characters, 30 labels. `WebSearchTool`: single line, 300 characters; an empty query counts against the search budget.

## Risks / Trade-offs

- [DNS rebinding: the host can resolve to another address between check and connect] → Open: not covered by this change. The check still stops direct and redirect-based attempts.
- [NFKC and the body cap change the content hash of website sources] → A watched website may be stored once more as a new post after the change. One-time effect.
- [A legitimate source on a private network can no longer be added] → `app.source.allow-private-addresses: true`.
- [Truncated bodies lose tail content] → 50000 characters is well above the article sizes used in composition.

## Migration Plan

No data migration. Rollback is a revert of the change.
