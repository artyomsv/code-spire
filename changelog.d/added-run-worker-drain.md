---
headline: A run worker can finish its builds before you update it
refs: artyomsv/code-spire#678
---
- Run `spire-drain 4260` in the run worker's container before an update. The worker then takes no new work, finishes what it has, and the command ends
  when nothing is left. New work waits for the next worker. The exact command and the exit codes are in deploy/README.md, "Several builds at a time".
- A drain cannot be taken back: the worker takes nothing until it is restarted or updated. A check that was sent just as the drain began can be reported as
  "could not run"; answer its gate then.
- The cancel of a build, a `/fix` or a run that you started by hand is now stored and sent again, for one day at most, until the run ends. Its reason can
  have 2,000 characters at most.
- A `/fix` that did not start for 30 minutes is cancelled when an automatic fix takes its place. A cancelled `/fix` counts for its two limits, unless
  the run worker says that it never began.
- On Docker you call it by hand. On Kubernetes a deploy asks for it by itself. The update to this version cannot use it yet, because the older run worker does not have the command.
