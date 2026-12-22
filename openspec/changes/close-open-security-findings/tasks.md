# Tasks

## 1. Prompt defences

- [x] 1.1 `UntrustedContent` delimits content and escapes forged tags; tests per forged variant
- [x] 1.2 `GuardedChatModel` adds the system message to every request; tests with and without a caller's own message
- [x] 1.3 Use blocks in scoring, dedup, compose, recap, judge and research prompts, and in search results
- [x] 1.4 Bound cluster topics and follow-up contexts from the dedup model

## 2. Network

- [x] 2.1 Backend and dashboard listen on `127.0.0.1`; test on the shipped configuration, checked on the running app
- [x] 2.2 `UrlGuard.recheck` after every response; tests for both fetchers

## 3. Architecture tests

- [x] 3.1 Only reviewed classes make HTTP requests, both fetchers use `UrlGuard`, only `ChatClientFactory` builds a model

## 4. Supply chain

- [x] 4.1 CycloneDX SBOM and the `dependency-scan` workflow, actions pinned by commit
- [x] 4.2 Upgrade packages with a known high or critical vulnerability

## 5. Records

- [x] 5.1 Update the attack catalogue, `knowledge/log.md`, the README and the review checklist

## 6. Measure the effect

- [ ] 6.1 Run `PromptInjectionProbe` with `-Dprobe.guard=false -Dprobe.label=no-system-message` and with the default, using a valid `OPENROUTER_API_KEY`
- [ ] 6.2 Record both results in `knowledge/security/`
