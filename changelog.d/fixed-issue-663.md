---
headline: The repair of a failed check finds errors that are far from the end of the job log
refs: artyomsv/code-spire#663
---
- With Review on auto, the factory handed an item over although the failed job named its error, because it read only the
  last 100 lines of the log. It now reads much further back, looks only at the steps that failed, and also uses the file
  and line GitHub shows as annotations on the check.
- When no repair can start, the reason now says whether a failed check could not be read, or was read and names no file,
  line or test. An administrator can set how much of each log is read (Settings → General, "CI log limit", 256 KiB by
  default), and the work item warns when a log is longer and shows its real size. Recheck an item that was handed over before this version.
