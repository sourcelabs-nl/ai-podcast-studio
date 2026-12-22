# untrusted-content-hardening Specification

## Purpose
Defines how the application treats content and URLs that third parties control, so that a malicious feed, page or LLM output cannot reach internal network addresses, hide instructions from human readers, or place unsafe links and unbounded text in stored or published output.

## Requirements

### Requirement: Outbound fetches only reach public http and https addresses

Every fetch of a source URL, a feed entry link (deep fetch) and every redirect target SHALL use the `http` or `https` scheme and SHALL resolve only to public addresses. Loopback, private, link-local (including cloud metadata), carrier-grade NAT, unique-local IPv6, multicast, unspecified, benchmarking (`198.18.0.0/15`), protocol-assignment (`192.0.0.0/24`) and reserved (`240.0.0.0/4`) addresses SHALL be refused, including IPv4 addresses written as IPv6 or carried in a NAT64 or 6to4 address. A redirect from `https` to `http` SHALL be refused. A deployment MAY allow private addresses through configuration; the default SHALL refuse them.

#### Scenario: Source URL on a loopback address
- **WHEN** a user adds an RSS or website source whose URL points to `127.0.0.1`, `::1` or `169.254.169.254`
- **THEN** the source is rejected with a message that the URL points to a local or private network address, and no request reaches that address

#### Scenario: Redirect to an internal address
- **WHEN** a public feed or page answers with a redirect to a private or loopback address
- **THEN** the redirect is not followed and the fetch fails

#### Scenario: Feed entry link to an internal address
- **WHEN** a feed entry links to a private address and deep fetch is enabled
- **THEN** the linked page is not requested and the feed body is used

#### Scenario: Private address inside a translated IPv6 address
- **WHEN** a URL points to a NAT64 (`64:ff9b::/96`) or 6to4 (`2002::/16`) address that carries a private or loopback IPv4 address
- **THEN** the URL is refused

#### Scenario: Blocked address during polling
- **WHEN** a polled source resolves to a refused address
- **THEN** the poll failure is classified as permanent

### Requirement: Feed responses are bounded in size

Reading a feed response SHALL stop with a failure once more bytes than a configurable maximum have been read, whatever `Content-Length` the server declares.

#### Scenario: Endless feed response
- **WHEN** a feed server keeps sending data past the maximum
- **THEN** the fetch fails and the poll failure is classified as transient

### Requirement: Source validation does not echo connection errors

Validation of a new source URL SHALL NOT return the underlying connection or exception message to the caller.

#### Scenario: Unreachable source URL
- **WHEN** a source URL cannot be reached
- **THEN** the error says the URL could not be reached, without the underlying exception text

### Requirement: Hidden HTML does not reach article text

Text extracted from web pages, deep-fetched articles and feed bodies SHALL exclude elements that a browser does not show: inline `display:none` or `visibility:hidden`, the `hidden` attribute, `aria-hidden="true"`, `noscript` and `template`.

#### Scenario: Page with hidden instructions
- **WHEN** a page contains visible text and a hidden element with other text
- **THEN** the extracted body contains the visible text and not the hidden text

#### Scenario: Page that hides its body until a script runs
- **WHEN** the `body` or `html` element itself is hidden
- **THEN** the visible elements inside it are still extracted

### Requirement: Fetched posts are sanitised before storage

Before a fetched post is stored, its title, author and body SHALL be NFKC-normalised, and its title, author, URL and body SHALL have Unicode tag characters (U+E0000 to U+E007F), zero-width characters, bidirectional controls and other control characters removed. Newline and tab SHALL be kept in the body only. The URL SHALL NOT be normalised, because that would make it a different URL. Zero-width joiner and non-joiner SHALL be kept, because emoji, Persian and Indic scripts need them. Title, author and URL SHALL be single-line and capped in length. The body SHALL be capped at a configurable number of characters.

#### Scenario: Invisible Unicode in a post
- **WHEN** a fetched title or body contains tag characters, zero-width spaces or bidi overrides
- **THEN** the stored post contains none of them

#### Scenario: Joiners in emoji and Persian text
- **WHEN** a fetched body contains a zero-width joiner or non-joiner
- **THEN** the stored body keeps it

#### Scenario: Multi-line title or author
- **WHEN** a fetched title or author contains line breaks
- **THEN** the stored value is a single line

#### Scenario: Oversized body
- **WHEN** a fetched body is longer than the configured maximum
- **THEN** the stored body is truncated to the maximum

### Requirement: Web search results are sanitised before use

The title, URL and snippet of a web search result SHALL be cleaned by the same rules as a fetched post and capped in length before they reach the research agent or the compose prompt, also when the result comes from the search cache. A result without a usable title or URL SHALL be dropped.

#### Scenario: Search result with invisible text and line breaks
- **WHEN** a search result has a title with line breaks, or a snippet with invisible characters or excessive length
- **THEN** the title is a single line, and the snippet has no invisible characters and stays within the cap

### Requirement: Published source links use safe schemes

The published `sources.html` SHALL render an article as a link only when its URL uses `http` or `https`. Any other article URL SHALL render the title as plain text.

#### Scenario: javascript URL in a feed entry
- **WHEN** an article URL is `javascript:alert(1)`
- **THEN** `sources.html` shows the article title without a link and contains no `javascript:` href

### Requirement: Labels and queries derived from LLM output are bounded

Covered-topic labels parsed from LLM output SHALL be single-line, capped in length and capped in number before they are stored; blank labels SHALL be dropped. Research agent search queries SHALL be single-line and capped in length before they are sent to the search provider.

#### Scenario: Label with line breaks and excessive length
- **WHEN** the recap response contains a covered-topic label with line breaks or longer than the cap
- **THEN** the stored label is a single line within the cap

#### Scenario: Oversized search query
- **WHEN** the research agent requests a search with a query longer than the cap or with line breaks
- **THEN** the search provider receives a single-line query within the cap
