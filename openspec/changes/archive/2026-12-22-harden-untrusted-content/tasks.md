# Tasks

## 1. URL guard and redirects (J1)

- [x] 1.1 Add `UrlGuard`, `BlockedUrlException` and `app.source.allow-private-addresses`; unit tests refuse `file:`, `ftp:`, `127.0.0.1`, `10.0.0.1`, `192.168.1.1`, `169.254.169.254`, `100.64.0.1`, `0.0.0.0`, `[::1]`, `[fc00::1]`, `[::ffff:127.0.0.1]` and accept a public address
- [x] 1.2 Add `PageFetcher` (Jsoup, manual redirects, guard per hop) and use it in `WebsiteFetcher` and `ArticleContentFetcher`; test: a local server redirecting to a blocked address is refused, and a blocked URL never reaches the server
- [x] 1.3 `RssFeedFetcher`: `Redirect.NEVER`, manual redirect loop with guard and https-to-http refusal, guard on deep-fetch links; tests: redirect to blocked address refused, deep fetch of a blocked entry link falls back to the feed body
- [x] 1.4 `PollFailure.classify` maps `BlockedUrlException` to permanent; `SourceService.validateUrl` stops echoing exception text; tests for both
- [x] 1.5 Existing fetcher tests that use local servers set `allowPrivateAddresses = true`; `mvn test` passes

## 2. Hidden HTML (H1)

- [x] 2.1 `ContentExtractor` removes hidden elements from the document before choosing the block, and offers `visibleText(html)`; test with `display:none`, `visibility:hidden`, `hidden`, `aria-hidden`, `noscript`, `template` fails before and passes after
- [x] 2.2 `RssFeedFetcher` uses `visibleText` for feed body and title; test with a hidden span in `content:encoded`

## 3. Sanitising stored posts (H2, H3, H4, J9)

- [x] 3.1 Add `UntrustedText` (`clean`, `singleLine`) with unit tests for tag characters, zero-width, bidi, control characters, NFKC, line breaks and caps
- [x] 3.2 Add `app.source.max-body-chars` (default 50000) to `AppProperties` and `application.yaml`
- [x] 3.3 `SourcePoller` sanitises every post before hashing and storing; test: a post with invisible characters, a multi-line title and an oversized body is stored clean and capped
- [x] 3.4 `RssFeedFetcher` makes entry links single-line before use; test: a link with CR/LF is stored and logged as one line

## 4. Safe links in sources.html (O1)

- [x] 4.1 `EpisodeSourcesGenerator` links only http and https URLs; test with `javascript:alert(1)` and `data:` URLs fails before and passes after

## 5. Bounded LLM-derived values (M2, M6)

- [x] 5.1 `CoveredTopicsExtractor` makes labels single-line, caps length at 120 and count at 30, drops blanks; test fails before and passes after
- [x] 5.2 `WebSearchTool` makes queries single-line and caps them at 300 characters; test verifies the query passed to `ResearchService`

- [x] 5.3 `WebSearchTool` cleans and caps the title, URL and snippet of every search result and drops unusable ones; tests cover both
- [x] 5.4 `ResponseSizeLimiter` fails a feed response above `app.source.max-feed-size`; test with an endless response
- [x] 5.5 `UrlGuard` refuses reserved IPv4 ranges and private IPv4 addresses inside NAT64 and 6to4; tests refuse them and accept public neighbours

## 6. Verification and records

- [x] 6.1 `mvn test` passes; restart the app and poll one RSS and one website source successfully
- [x] 6.2 Update `knowledge/security/attack-catalogue.md` results for J1, H1 to H4, O1, M2, M6 and J9; run the code reviewer and fix violations
