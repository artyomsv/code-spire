---
headline: Maven 3.9 and Yarn can download when a repository has a list of hosts or open internet
---
- With **What it may open** set to a list of hosts or to open, Maven 3.9 and Yarn 2 or later did not use the run's proxy. They went
  straight to the internet and timed out, in the checks and for the agent. They now get the proxy in the way that they read it.
- Maven 3.9 now prints a warning that its HTTP client uses system properties. That is not a fault.
- Yarn now asks a registry on `localhost` through the proxy too, because it has no list of hosts that go direct.
