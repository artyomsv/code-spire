---
headline: A build whose checks did not run can be accepted unverified and go on
refs: artyomsv/code-spire#615
---
- A work item whose build setup has no check commands used to wait at the verify decision with only
  Retry build and Stop, and a retry gave the same result. The decision now offers **Accept
  unverified** to an administrator, with a required note: the next plan step builds, or the pull
  request opens, and no new build runs.
- The result stays "not checked". The item's history and the pull request say that the build was not
  verified, who accepted it and why.
- A failed check cannot be accepted, and a build whose commits are gone cannot either. A ticket
  command cannot accept: it carries no note.
- Retry build is not offered when the item has no check commands, because a new build would stop
  unverified again. A plan or build decision now says so before anything is built.
- A decision that was open before the upgrade can be answered with Accept unverified. An older
  version does not know an acceptance and will not deliver that build, so do not roll back after one
  was given.
