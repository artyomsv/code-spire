---
headline: A review gets stricter about what it posts each round, so a pull request ends in fewer rounds
---
- Round 1 posts every finding. From round 2 a new finding is posted only when it is a Blocker, or a Major on a line changed
  since the last review, and only Major and above block. From round 4 only a new Blocker is posted; a Major still open
  from an earlier round blocks until it is settled.
- Two repository settings choose these rounds: "Only Major and above block from round" (now 2 by default, was 3) and the
  new "Only Blockers block from round" (4 by default).
- A finding in a document, such as a runbook or a README, is posted in the first review only and does not block approval,
  except a security Blocker. Turn on
  "Documents can block approval" in the repository's settings to change that.
- An approval says that no further push is needed.
- Findings that were not posted are counted in the review and shown on its page under "Not posted".
- The round limit in Settings → General is removed. A limit of 0 (never) is kept for every repository.
- Upgrade: roll the review worker before the orchestrator. A Major threshold of 3 becomes 2, also where you chose 3: set it
  again if you want it. A repository with its own review prompt does not get the new rule that lost user data is a
  Blocker.
