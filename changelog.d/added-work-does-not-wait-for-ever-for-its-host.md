---
headline: Work no longer waits for ever for the host of its build
refs: artyomsv/code-spire#680
---
- When the host that has a finished build takes no work and another host does, the item and the bell now say so.
- After `SPIRE_FACTORY_HOST_WAIT` (60 minutes) the wait ends. A check ends as "could not run", a later plan step asks you, and a
  retry starts from the base. A delivery waits without a limit until the host is back.
- No permit goes to a host that has no run worker at work. Before, such a delivery stopped its item.
- After a host gets a new name, or its old one back, its run worker tells the orchestrator where the older builds are.
- A build that only the build store has is delivered by any Docker host, also when the host that made it is gone.
- The run page names the host that has the build on its disk.
