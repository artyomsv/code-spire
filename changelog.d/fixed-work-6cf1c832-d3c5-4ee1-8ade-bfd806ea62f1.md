---
headline: Other builds can keep using S3 while a Docker publisher image downloads
refs: artyomsv/code-spire#741
---
- When a worker reports that it needs the publisher image, only that delivery waits.
  It gets a fresh permit after one minute without raising a store outage warning.
