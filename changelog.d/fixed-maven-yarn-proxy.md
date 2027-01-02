---
headline: Maven and Yarn can download when a repository has a list of hosts or open internet
---
- With **What it may open** set to a list of hosts or to open, Maven 3.9 or later and Yarn 2 or later did not use the proxy of the run. They
  timed out, in the checks and for the agent. They now get the proxy in the way that they read it.
- A command that replaces `JAVA_TOOL_OPTIONS`, and does not add to it, loses this for Maven. Yarn now asks a registry on `localhost` through the proxy too.
