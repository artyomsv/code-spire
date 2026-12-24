---
headline: An open finding is no longer left out of the count when a closed one has no comment
refs: artyomsv/code-spire#624
---
- When a re-review judged a finding that has no inline comment, every finding carried over from earlier rounds was left out of
  the open count. A blocker that was still open could then be missing from the verdict, the land check and the reviews list.
