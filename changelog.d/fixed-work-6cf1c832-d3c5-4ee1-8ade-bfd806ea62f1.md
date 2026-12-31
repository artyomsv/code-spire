---
headline: Other builds can keep using S3 while a Docker publisher image downloads
refs: artyomsv/code-spire#741
---
- If Docker pruned the publisher image after a build moved to S3, the worker downloads it
  in the background. The delivery gets a fresh permit after one minute and keeps the approved
  commit without rebuilding or raising a store outage warning.
- If the pull fails and the image is still missing, the next successful claim reports the
  image problem without pushing. Check the image reference and registry access on that host.
