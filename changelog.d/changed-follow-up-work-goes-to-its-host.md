---
headline: A check goes to a host that can read its build
refs: artyomsv/code-spire#680
---
- The check of a finished build, the next plan step and a retry now go to a run worker on a host that can read that build.
  When that host is full, only this work waits, and other work goes on. When it is away, the wait has a limit (`SPIRE_FACTORY_HOST_WAIT`).
- When such work still reaches a run worker that cannot read the build, that worker starts nothing and gives it back. It is
  then sent again. Before, the build counted as lost. Update the orchestrator before the run workers.
- With one host nothing changes.
- When you change the name of a host, run the statements of deploy/README.md, "The name of the host", with the name that this host had before.
