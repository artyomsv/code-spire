---
headline: With Review on auto, the factory can repair failed checks that stopped the review
---
- When the review of a factory pull request was skipped because of failed checks, an item whose Review is `auto` can
  start a repair build on the same branch, within the item's limits. With Review `approve` the factory starts no
  repair build.
- The repair gets a short diagnostic from a failed check when one is available. When no failed check has one, no
  repair starts and the item waits for a person.
- When the fixer reports an unrepaired check, or its report is missing or detected as incomplete, that build is not
  pushed. The item returns to Review with a reason and a Stop action.
- The round history tells check rounds from finding rounds, and shows failed checks by number, without job names or
  log text.
- Upgrading: roll every run worker together with the orchestrator (migration V156). An older run worker does not say
  that a fixer's report is incomplete, so an incomplete repair could be pushed.
