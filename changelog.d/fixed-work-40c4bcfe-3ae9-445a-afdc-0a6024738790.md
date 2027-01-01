---
headline: A failed image refresh keeps the last verified models and thinking levels
---
- Reviews, replies, builds, drafts and `/fix` keep using the pinned image while its configured
  reference stays the same. A run still fails if the worker cannot obtain that image.
- An unavailable image gets up to three extra refresh attempts, starting after one minute
  and spaced at least a minute apart. Regular refresh continues after those attempts.
  Turning catalogue refresh off also disables retries.
