---
headline: With Review on auto, the factory fixes what blocks its pull request and asks for a new review
refs: artyomsv/code-spire#623
---
- When the review of a factory pull request holds it, an item whose Review is `auto` now builds one fix
  on the same branch, verifies it, pushes it and waits for the next review. The loop ends when nothing
  blocks at the repository's "Block approval at" level, and the item goes on to land.
- Each round fixes only the findings that block. Lesser findings stay for a person.
- An item limit, a failed fix run, a stop, or a finding the fixer judged wrong hands the item to you.
  A judged-wrong finding pushes nothing; its reason is shown under the Review step.
- The work item page lists each round: the head it fixed, its run, its verify, and what still blocks.
- A `/fix` on a pull request the factory is fixing is refused until the next review is in. A person who
  pushes to the pull request takes it over, as before.
- Other Review modes keep the earlier behaviour: a blocking review waits for a person.
- Upgrade: the orchestrator migration V152 adds the table `work_review_fix`.
