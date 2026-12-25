---
headline: A run worker on Docker uses your S3 bucket too
refs: artyomsv/code-spire#675
---
- With S3 selected, a run worker on Docker sends each finished build to the bucket. When the bucket is known to have the whole build, its containers, volumes and networks are removed from the
  host, and checks, later steps, retries and deliveries read the bucket. Until then the build stays on its disk. A build that starts with Disk selected is not put in a bucket.
- The bucket must be reachable from a container on Docker's default network, and not only from the host. An `http://` bucket must be reachable without the company proxy.
- With Disk selected too: when the run worker stops during a delivery and the container that pushes is gone after that, nothing is pushed a second time. The delivery ends and says that nobody knows
  whether it pushed.
- An approved delivery of a build in a bucket now has at least 5 minutes, because the build is downloaded first. The download may take about 4 minutes on Docker. A build that needs
  longer waits: deploy/README.md, "Build storage", says what to do.
- Use one Docker host for each database.
- Upgrading, also with Disk selected: first let builds, checks and open deliveries end, and stop the old run worker. Then update the orchestrator before the run worker, and the publisher image with the run worker. If you set the record ages of the run worker yourself, read
  docs/HISTORY.md, "Upgrading from v0.5.0". Going back to an older version needs steps too; they are there as well.
