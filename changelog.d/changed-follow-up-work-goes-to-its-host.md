---
headline: A check goes to a host that can read its build
refs: artyomsv/code-spire#680
---
- The check of a finished build, the next plan step and a retry now go to a run worker on a host that can read that build.
  When that host is full, only this work waits, and other work goes on.
- With one host nothing changes. All builds still need one host.
- When you change the name of a host, run all the statements of deploy/README.md, "The name of the host". Without the last
  one, this work waits for the old name.
