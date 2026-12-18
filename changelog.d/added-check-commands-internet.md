---
headline: A repository's internet setting now covers its check commands
---
- "What it may open" (Repositories → Factory) now also governs a build's check commands. With a list of hosts or with
  Open, a check downloads through a proxy of its own. With Off, a check has no network.
- On Kubernetes a check command still has no internet access when the repository has no setting. Choose a list or Open
  for a repository whose checks download packages.
- On Docker nothing changes for a repository with no setting: its checks keep the host's network. Off now closes them.
- Check commands behind a proxy get the proxy variables and the Java proxy options (`JAVA_TOOL_OPTIONS`), so Gradle
  and Maven download through it. Each such Java command prints one line, "Picked up JAVA_TOOL_OPTIONS".
- Behind a corporate proxy, a list and Open are refused for checks on Kubernetes, as for builds. On Docker they need
  the egress proxy (`SPIRE_RUN_EGRESS_MODE` not `off`) and Docker Engine 28. A refused check shows as "could not
  run", and the run worker's log names the reason.
- The sites a check asked for are not listed on the run page yet.
