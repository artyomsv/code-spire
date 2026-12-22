---
headline: With Review on auto, the factory repairs failed checks that stop the review
---
- With "Start review" set to "After checks finish", failed checks skip the review of a factory pull request.
  An item whose Review is `auto` can now start a repair build for that commit, at most once for each commit and
  within the item's limits, with verdict labels on or off. The repair follows the item's Verify setting and goes
  to the same branch, and the item then waits for the checks and the review again. With Review `approve` the item
  still waits for a person.
- The repair targets the failed checks that the review waits for ("Wait for"). It gets the usable errors from each
  check's log, and a mark for a check without one. When no check has a usable error, or more than 12 checks
  failed, no repair starts and the item waits for a person.
- When the fixer leaves a check unrepaired, or its report is missing or incomplete, nothing from that build is
  pushed. The item returns to Review with the reason and a Stop action, and the pull request stays open.
- The round history tells check rounds from finding rounds. A round whose own push fails the checks shows the commit
  it started from, the commit it pushed and an unknown remaining count. Failed checks have numbers there, without
  job names or log text.
- Upgrading: roll every run worker together with the orchestrator (migration V156). An older run worker does not say
  that a fixer's report is incomplete, so an incomplete repair could be pushed.
