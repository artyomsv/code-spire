---
headline: Run workers drop log filter credentials after any worker releases a build
refs: artyomsv/code-spire#677
---
- The releasing worker immediately drops the build credentials, store link, data key
  and publication credentials from its log filter. Other workers do so on the first
  heartbeat that sees the completed release, even while idle. Other held builds
  keep their log protection. Removing these references does not guarantee immediate
  erasure from memory.
- If the release check fails, log protection stays in place until a successful retry.
  Workers retry on the next heartbeat without changing how they report liveness.
