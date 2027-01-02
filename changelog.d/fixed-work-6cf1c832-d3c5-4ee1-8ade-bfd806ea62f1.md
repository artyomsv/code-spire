---
headline: A delivery waits when its publisher image must be downloaded again
refs: artyomsv/code-spire#741
---
- Only on Docker with builds in an S3 store: when the publisher image is gone from the host, the run worker downloads it first and then
  delivers the approved build. Before, the item could stop because its permit ended.
- The download can take up to 10 minutes. Nothing is built again. When the download fails and the image is still missing, the delivery
  fails and nothing is pushed: check the image name and the registry login on that host.
