---
headline: Run workers forget the secrets of a finished build sooner
refs: artyomsv/code-spire#677
---
- A run worker keeps the secrets of a build in memory to hide them in its log. With several run workers, each one now forgets them soon
  after any of them released the build.
