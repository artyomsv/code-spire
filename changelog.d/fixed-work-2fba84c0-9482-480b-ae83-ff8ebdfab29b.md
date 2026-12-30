---
headline: Run workers drop publication credentials when they release retired builds
refs: artyomsv/code-spire#677
---
- The worker that releases a retired build now removes its publication credentials
  from the log filter along with the build credentials, store link and data key.
