---
headline: A run worker on Docker uses your S3 bucket too
refs: artyomsv/code-spire#675
---
- With S3 selected, a run worker on Docker puts each finished build in the bucket and then removes its containers, volumes and networks from the host. Checks,
  later steps, retries and deliveries read the bucket. With Disk selected nothing is put in a bucket.
- The bucket must be reachable from a container on Docker's default network, and not only from the host. Behind a company proxy, name an `http://` bucket in
  `SPIRE_RUN_NO_PROXY`.
- An approved delivery of a build in a bucket now has at least 5 minutes, because the build is downloaded first. The download may take about 4 minutes on Docker. A build that needs
  longer waits: deploy/README.md, "Build storage", says what to do.
- Use one Docker host for each database.
- Upgrading: update the orchestrator before the run worker, and the publisher image with the run worker. If you set the record ages of the run worker yourself, read
  docs/HISTORY.md, "Upgrading from v0.5.0". Going back to an older version needs steps too; they are there as well.
