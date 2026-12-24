---
headline: A run worker can finish its builds before you update it
refs: artyomsv/code-spire#678
---
- Run `spire-drain 4260` in the run worker's container before an update. The worker then takes no new work, finishes the builds, checks, fixes and reviews that it has, and the command
  ends when nothing is left. Commands that arrive meanwhile wait for the new worker.
- A drain cannot be taken back: the worker takes nothing until it is restarted or updated. The exact command and the exit codes are in deploy/README.md, "Several builds at a time".
- A check that was sent just as the drain began can be reported as "could not run" when the next worker comes late. Answer its gate then.
- When a run worker stops with work in hand, its log now names each run that is cut.
- This is for Docker. On Kubernetes, update the run worker when no build runs, as before.
- The update to this version cannot use it yet, because the older run worker does not have the command.
