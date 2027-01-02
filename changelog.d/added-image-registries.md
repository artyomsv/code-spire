---
headline: Save the logins of your image registries and pick one for the images of checks
---
- **Settings → Image registries** is a new page for administrators. Add a registry with its address, path, user name and secret, and press
  **Test**. A saved secret is encrypted and never shown again. One registry is selected as the place for the images of checks.
- **Test** saves and reads a very small image from the orchestrator. It does not test the run worker or the nodes of a cluster.
- The registry must use HTTPS with a certificate that the app trusts.
- You need a registry only when a check has tools of its own: on Kubernetes always, on Docker when you want one.
