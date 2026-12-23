---
headline: The repair of a failed check finds errors that are far from the end of the job log
refs: artyomsv/code-spire#663
---
- With Review on auto, the factory handed an item over although the failed job named its error, because it read only the
  last 100 lines of the log. It now reads much further back, looks only at the failed steps when the log marks them, and
  also uses the file and line of GitHub's error annotations on the check.
- When the failed checks give a repair nothing to work on, the reason now tells checks that could not all be read, or were
  too many, from checks that name no file and line or test.
- An administrator can set how much of each log is read (Settings → General, "CI log limit", 256 KiB by default). The work
  item warns when a log is longer, and shows the size of the largest one when it is known.
- Upgrading: roll the orchestrator (migration V157). Recheck an item that was handed over before this version.
