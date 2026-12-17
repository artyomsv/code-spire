---
headline: Choose what the agent may open on the internet
---
- Each repository can say what the agent that writes its code may open on the internet: as installed, off, a list of hosts,
  or every site (Repositories → Factory → What it may open). It covers fixes, manual runs and builds. Reviews,
  specifications and plans never get it.
- An approval shows the setting and covers it. After a change, a plan the factory
  wrote and that still waits must be written again; a task copied from its ticket keeps the setting its decision shows.
- The run page lists the sites a run asked for, and says which were opened, refused or not reached.
- On Kubernetes, `runWorker.runs.egress.agentCidrs` lets a listed host on a private address, such as your own package
  registry, be reached. The default quota of the run namespace is now 14 pods, 17 CPUs and 18 GiB.
- Upgrading: roll every run worker before the orchestrator, and stop the old orchestrator before the new one starts.
