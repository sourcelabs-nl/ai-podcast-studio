# Proposal

## Why

The security review (`knowledge/security/attack-catalogue.md`) left findings open: no LLM call told the model that article text is data, the API without a login listened on every network interface, a host could change its DNS answer after the address check, the guards relied on convention, and nothing scanned dependencies.

## What Changes

- Every LLM request starts with one system message that says how to read outside content. The model wrapper adds it, so no stage can leave it out.
- Outside content and text derived from it (articles, summaries, labels, recaps, scripts, search results) is placed in delimited blocks in every prompt.
- The backend and the dashboard listen on `127.0.0.1` only.
- A fetched response is discarded when its host resolves to an internal address after the request.
- Architecture tests fail the build when new code bypasses the URL guard or the model wrapper.
- A CycloneDX SBOM is built with the backend, and a CI workflow scans it and the frontend lockfile.
- Vulnerable versions of Tomcat, jsoup, Next.js and other frontend packages are upgraded.

## Capabilities

### New Capabilities
- `prompt-injection-defence`: how outside content is marked in prompts.
- `dependency-scanning`: the SBOM and the vulnerability scan.

### Modified Capabilities
- `untrusted-content-hardening`: responses from a host that changed its DNS answer are discarded.
- `app-lifecycle-scripts`: both services listen on loopback only.

## Impact

- Code: `llm/` (`UntrustedContent`, `GuardedChatModel`, prompt builders), `agent/`, `eval/ScriptJudge`, `source/UrlGuard` and both fetchers, `application.yaml`, `pom.xml`, `frontend/package.json`, `.github/`.
- Behaviour: other devices on the network can no longer open the dashboard or the API. All prompts change, so cached LLM answers from before are not reused.
- No schema or API changes.
