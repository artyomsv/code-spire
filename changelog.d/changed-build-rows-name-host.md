---
headline: A run worker removes the disk of a build only on the host that made it
refs: artyomsv/code-spire#680
---
- A run worker on another host could record a finished build as removed while its disk was still there. Each build now has
  the name of its host, and only that host can say that the disk is gone. After that, any Docker host can close the build.
  All builds still need one host.
- With Podman, or with a proxy in front of the Docker socket that refuses `/info`, set `SPIRE_RUN_HOST_ID` before you
  update. Without a name the run worker does not start.
