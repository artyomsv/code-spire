---
headline: A private image on Docker Hub can be pulled with the login of the deployment
---
- On Docker, the run worker gave its login for Docker Hub (`SPIRE_RUN_REGISTRY_HOST` is `docker.io`) to the daemon under a name that
  a daemon with the containerd image store does not use, so it pulled with no login. It now uses the address that Docker expects.
