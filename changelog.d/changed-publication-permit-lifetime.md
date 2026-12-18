---
headline: A delivery's permit can last longer than 30 seconds
---
- An approved delivery gives its publisher a permit to push. It lasted 30 seconds, which a publisher that starts as a
  pod on Kubernetes cannot meet. Its lifetime is now a setting of the orchestrator,
  `SPIRE_FACTORY_PUBLICATION_PERMIT_SECONDS` (30 to 3600). The default stays 30.
- The Helm chart sets 300 when it deploys the run worker (`factory.publicationPermitSeconds`).
- A push may still land this long after an item lost its authority, where a started publisher cannot be stopped.
