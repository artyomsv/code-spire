---
headline: A build in your S3 bucket no longer uses a disk on Kubernetes
refs: artyomsv/code-spire#683
---
- With S3 selected, the disk of a finished build is deleted as soon as the bucket has the whole build. Checks, later steps, retries and
  deliveries then read the bucket. A build whose upload failed stays on its disk, as before.
- The bucket then has the only copy. Do not delete it or its objects while builds wait, and set no rule that deletes objects by age.
- When the bucket does not answer, a delivery waits until it does, a check says that it could not run, and a later plan step can be
  retried. Press Retry build for a first build only when the bucket answers: else the item fails, and Readmit builds again from the base.
- Upgrading on Kubernetes: stop the old run worker and wait until its pod is gone, before you update. Going back to an older version needs
  steps too. Both are in docs/HISTORY.md, "Upgrading from v0.5.0".
