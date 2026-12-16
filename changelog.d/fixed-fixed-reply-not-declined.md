---
headline: A reply saying a finding is fixed no longer closes it as declined
refs: artyomsv/code-spire#569
---
- When a person answered a finding with "Fixed in <commit>", the reviewer could record the finding as declined. A
  declined finding is not checked again, and a new finding like it is dropped.
- Such a reply now leaves the finding open, and the next review checks the code. Findings declined before this
  release stay declined.
