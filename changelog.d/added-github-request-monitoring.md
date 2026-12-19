---
headline: GitHub API requests are counted and each account's rate limit is read
---
- The orchestrator and the review worker count every request they send to a GitHub API, by account and request type,
  and keep the rate-limit numbers GitHub reports for each account. `GET /api/usage/forge-api` returns both; the
  dashboard block follows in a later release.
- Upgrading: one migration adds three tables. Roll the orchestrator before the review worker.
