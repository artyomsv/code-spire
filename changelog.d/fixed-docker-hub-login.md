---
headline: The login for Docker Hub is sent under the address that Docker expects
---
- On Docker, with `SPIRE_RUN_REGISTRY_HOST` set to `docker.io`, the run worker gave its login to the daemon under a name that a daemon
  with the containerd image store does not use. The daemon then asked with no login, and a private image could fail. The new
  address was tested, but no private image was pulled.
