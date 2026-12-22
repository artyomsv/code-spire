---
headline: An API key is never inside the agent of a run, builds included
refs: artyomsv/code-spire#662
---
- Every run now keeps its model credential in a separate proxy container by default. Before, on Docker,
  a build had its API key in the container that runs the agent's code.
- A run on an API key that would have no such proxy is refused, and the run page says what to change. A run
  on a subscription seat still starts.
- On Docker a build still downloads packages, and a repository's list of sites, or every site, keeps working.
- **Before you upgrade the run worker on Docker:** make sure that its host has, or can pull, the
  model proxy image, because builds need it now too. Remove `SPIRE_RUN_CREDENTIAL_PROXY_MODE` from your
  settings if it is `REVIEWS` or `OFF`. Do not set `SPIRE_RUN_EGRESS_MODE` to `off` if you pay with an API key.
  The compose files now give that setting to the run worker. Before, they ignored it.
