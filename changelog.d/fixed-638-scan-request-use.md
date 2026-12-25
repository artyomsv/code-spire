---
headline: The factory's ticket scan no longer uses up the GitHub request limit
refs: artyomsv/code-spire#638
---
- The scan reads a ticket only when it has a factory label or a work item, or when the tracker's list does not state its labels. It asks the
  tracker only for tickets that changed since the last scan, and reads the whole list every six hours, after a Refresh by an admin,
  and after a change of the policy, the account or the allowed people. This is the same for GitHub, GitLab and Jira.
- An item that waited because the tracker did not answer goes on by itself after the next good read of its ticket.
- A ticket without a factory label gets no work item any more. The items that such tickets already have leave the Work items list at the first
  scan of their source after the update, unless anything ever happened to them. Nothing is deleted, and a factory label brings an item back.
- The scan of one source sends about 100 requests in five minutes at most. On GitHub it also stops while the account has few requests left, so reviews and
  builds keep theirs. It goes on at the ticket where it stopped. A few of these requests are kept for the check that hides a ticket's title when the bot may no longer read the ticket.
- When the tracker refuses a read because of its rate limit, the preparation of a ticket waits for the reset and does not count it as a failed
  try. The item stays under **Running** and says what it waits for. It waits like this six times in a row at most; a refusal after that counts as a failure.
  An item whose specification or plan run was already queued then stops, and you must re-admit it.
- Upgrading: V179 runs at the start of the orchestrator. Do not run an older orchestrator beside the new one. Going back to an older version
  needs one SQL command: docs/HISTORY.md, "Upgrading from v0.5.0".
