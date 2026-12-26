---
headline: A short fault of the runtime or the database no longer stops a finished build before its delivery
refs: artyomsv/code-spire#679
---
- When a finished build is ready for delivery, the run worker now tries again for as long as it is allowed to deliver, for 5 minutes at most.
  When too little of that time is left, the delivery starts again about a minute later.
  Before, one failed question to the cluster, to Docker or to the database stopped the work item, and the build was lost.
- A run worker that was drained by hand and still runs now gives another run worker more time to take a delivery.
  Before, it could put the same delivery off again and again when the other one was slow.
