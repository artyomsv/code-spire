---
headline: An API key is never inside the agent of a run, builds included
refs: artyomsv/code-spire#662
---
- Every run now keeps its model credential in a separate proxy container by default. Before, on Docker,
  a build had its API key in the container that runs the agent's code.
- A run on an API key that would have no such proxy is refused. A run on a subscription seat is not refused for this,
  except a review of a fork.
- With the default egress mode a Docker build still downloads packages, and a repository's list of sites, or every site,
  keeps working. Specification and plan runs on Docker that use the model
  proxy now reach only the model.
- **Before you upgrade the run worker on Docker:** update the orchestrator first. Make sure that the worker's host has, or
  can pull, the model proxy image, because builds need it now too. If you build the images yourself, build
  `spire-model-proxy`. Remove `SPIRE_RUN_CREDENTIAL_PROXY_MODE` from your settings if it is `REVIEWS` or `OFF`.
- The compose files ignored `SPIRE_RUN_EGRESS_MODE` before and use it now, so check it in `.env`. `off` refuses each run on
  an API key. `enforce` stops package downloads, unless the repository has its own internet setting.
