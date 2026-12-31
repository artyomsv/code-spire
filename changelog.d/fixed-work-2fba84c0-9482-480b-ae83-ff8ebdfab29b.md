---
headline: Each run worker stops using the secrets of a finished build in its log filter
refs: artyomsv/code-spire#677
---
- A run worker keeps the secrets of a build in memory to hide them in its log. With several run workers, the others now drop them too,
  when they next see in the database that the build was released. Before, they kept them until a restart.
