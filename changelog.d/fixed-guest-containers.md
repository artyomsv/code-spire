---
headline: Each run worker removes the containers that it made for a build of another host
refs: artyomsv/code-spire#680
---
- A build in a build store can be checked and delivered on another Docker host than its own. What stayed there after a crash, sometimes with the access token of the repository, is now removed by a run worker of that host.
- A check or a delivery of another host is no longer recorded as removed or ended by a host that cannot see it. On Docker, when a host gives no sign of life for two hours, its open delivery is ended with "may have pushed" or "nothing was pushed".
- When the name of a host changes, the log now has five statements for each old name. Until you run them, its older builds stay on its disk. All builds still need one host.
