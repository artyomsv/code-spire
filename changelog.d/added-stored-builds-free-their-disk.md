---
headline: The disk of a build is freed when your S3 bucket has the build
refs: artyomsv/code-spire#683
---
- With S3 selected, the disk of a finished build is deleted when the bucket is known to have the whole build. Checks, later steps, retries and
  deliveries then read the bucket. A build whose upload failed stays on its disk, as before.
- With an `http://` bucket the disk is deleted later, 45 minutes or more after the build was stored. The app first waits until the upload link has ended,
  and then checks that all of the build can be read. The bucket must also have an IPv4 address (a name that leads to one is fine), or the disk stays. Leave room in the quota for these disks, or use `https://`.
- The bucket then has the only copy. Do not delete it or its objects while builds wait, and set no rule that deletes objects by age.
- When the bucket does not answer, a delivery waits until it does and the Deliver step says so, a check says that it could not run, and the next plan step
  waits. Retry build says that the bucket does not answer, and the decision stays open so that you can press it again later.
  An `/approve` comment that would retry the build is not taken either, and a reply says so; write it again later.
  A build that was sent just before the bucket stopped answering can still fail.
- Upgrading on Kubernetes: stop the old run worker and wait until its pod is gone, before you update. Going back to an older version needs
  steps too. Both are in docs/HISTORY.md, "Upgrading from v0.5.0".
