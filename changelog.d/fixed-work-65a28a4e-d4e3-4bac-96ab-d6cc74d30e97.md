---
headline: Automatic review can repair migration collisions before land approval
---
- A failing commit status with a description can start a repair when checks skip review,
  even without a job log or when a job with the same name passes.
- If the status fails after review, the factory can withdraw the unanswered land gate
  and start one repair without asking anyone to approve the failing commit.
- The fixer uses the merged base to renumber branch migrations and update references.
  If the base cannot be confirmed, the factory waits without spending an attempt.
- The repair updates the same pull request and preserves competing pushes. The repaired
  commit needs all counted checks to pass, a fresh passing review and a new land approval.
