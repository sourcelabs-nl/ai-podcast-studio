---
okf_version: "0.2"
type: finding
title: On the already-covered gate, Liquid d1.3-ultra catches 18 of 20 repeats with no false exclusions at Jev's price, where Jev 1.13 catches 12
answers: choosing or replacing the decision model behind the dedup already-covered gate, or judging whether a Decision Index ranking transfers to this pipeline
status: stable
method: >
  2026-12-14, three runs against OpenRouter's POST /api/alpha/decisions with this
  project's key. One batched request per model, built as CoveredTopicGate builds
  it: the gate's two noul questions per candidate, summaries cut to 300
  characters, excluded when covered >= 0.8 and new-development < 0.5. Covered
  topics: the 100 distinct topic labels of episodes 354 to 360. Planted repeats:
  the first 20 articles of episode 360, whose topics are in that list (6 of
  episode 360's 21 links carry follow-up context, so a few planted articles may
  legitimately pass as follow-ups). Fresh: the 23 articles of episode 361, which
  the production gate let through. Cost from each response's usage.cost, latency
  around the HTTP call.
model_version: liquid/d1.3-ultra-20261130
stale_after: 2027-02-14T00:00:00Z
generated:
  by: claude-opus-5-5
  at: 2026-12-14T00:00:00Z
---

# Decision models on the already-covered gate

| model | repeats caught | fresh excluded | latency | cost per request |
|---|---|---|---|---|
| `typesafe/jev-1.13` | 12, 12, 13 of 20 | 0 of 23 | 500-590 ms | $0.00054 |
| `typesafe/jev-1.14` | 10 of 20 (1 run) | 0 of 23 | 300 ms | $0.00054 |
| `liquid/d1.3-ultra` | 18 of 20, all 3 runs | 0 of 23 | 640-670 ms | $0.00054 |
| `baseten/mammoth-1` | 19 of 20, all 3 runs | 1 of 23 | 880-960 ms | $0.00157 |
| `perplexity/pplx-decider-v1.3:free` | 19 of 20, all 3 runs | 1 of 23 | 920-930 ms | $0 (free tier) |
| `baseten/bison-1` | 18 of 20 (1 run) | 7 of 23 | 1,120 ms | $0.00158 |

- **d1.3-ultra is the only model that both catches more than Jev and excludes no
  fresh candidate.** It costs the same per request. A cold single-question probe
  took 3.9 s, so the gate's 30 s timeout matters more than the warm figure.
- **Jev 1.14 is not an upgrade here**: it catches fewer repeats than 1.13.
- **A Decision Index rank does not transfer directly.** Bison scores near the top
  of Artificial Analysis Decision Index v2.1 (75.9) and excludes 7 fresh
  candidates here; Jev 1.14 scores 66.2 and catches the fewest repeats.
- **Not every decision model takes the gate's request.** `nace-ai/drex-max`
  rejects more than 64 questions per request (422), and the gate sends two per
  candidate. SubQ Snap 1.3 and GLiDE v1.3, the top two in the index, are not
  served on OpenRouter.

Every model above answered on the same request shape as Jev, so switching is a
model id. See [[jev-decisions-endpoint]] for the endpoint itself and
[[decision-model-and-eu-hosting-alternatives]] for Clef and EU-hosted options.
