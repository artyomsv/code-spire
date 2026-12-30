---
headline: Automatic review can repair a failing commit status without a job log
---
- When failed checks skip review, a status description alone can start one repair on the current head.
- A failing commit status keeps its description even when a successful job shares its name.
- Check repairs can merge the current base commit even when Git reports no conflict.
  If the base cannot be confirmed, the repair waits without using an attempt.
- Migration repair instructions use the merged base to choose versions even when a status suggests
  an older number. They also call for updating references in code, tests and documentation.
- If a counted status fails after review, the factory can withdraw the pending land approval
  and start the repair without asking anyone to approve the failing commit.
