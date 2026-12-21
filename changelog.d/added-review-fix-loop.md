---
headline: With Review on auto, the factory fixes what blocks its pull request and asks for a new review
refs: artyomsv/code-spire#623
---
- When the review of a factory pull request holds it, an item whose Review is `auto` now builds one fix
  on the same branch, verifies it, pushes it and waits for the next review. The loop ends when nothing
  blocks at the repository's "Block approval at" level, and the item goes on to land.
- Each round fixes every open finding, the blocking ones first, so no finding is left for a person. As
  rounds go on, the repository's severity ladder lets fewer findings block, so the loop comes to an end.
- An item limit, a failed fix run, a stop, or a blocking finding the fixer judged wrong hands the item
  to you. A judged-wrong blocking finding pushes nothing; its reason is shown under the Review step. A
  judged-wrong lesser finding is skipped: the rest of the fix is pushed.
- The work item page lists each round: the head it fixed, its run, its verify, and what still blocks.
- A `/fix` on a pull request the factory is fixing is refused until the next review is in. A `/fix` that
  was first is waited for; if it pushes, the item is handed to you. A person who pushes to the pull request
  takes it over, as before.
- An item handed to you from a review fix keeps its pull request open. Fix the findings by hand, or use
  Stop on the work item page.
- Other Review modes keep the earlier behaviour: a blocking review waits for a person.
- Upgrade: the orchestrator migration V152 adds the table `work_review_fix`.
