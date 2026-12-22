---
headline: The factory repairs a pull request that conflicts with its base while its review waits
refs: artyomsv/code-spire#664
---
- GitHub runs no checks on a pull request that conflicts with its base branch, so its review waited for checks that never
  started. With Review on auto, the factory now merges the base branch and resolves the conflict, in the same run as the
  repair of failed checks when there are both. An item that already waits is picked up by itself. When the repair fails or
  a limit is reached, the reason names the conflict.
- With another Review mode, and on every other pull request, the wait now says that the pull request conflicts.
- A conflicting pull request on which no check is required waits about 5 minutes longer before its review starts.
