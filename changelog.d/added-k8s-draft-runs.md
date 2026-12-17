---
headline: Specification and plan runs now work on Kubernetes
---
- A Kubernetes run worker now writes a ticket's specification and plan. Builds do not run there yet: after the plan is
  approved, a build fails with `kubernetes_cannot_build`.
- If a Docker run worker runs beside it, set `runWorker.buildLane: "off"` on the Kubernetes one. Without it, Kubernetes
  takes some of the builds and refuses them, and can mark a running check as "could not run".
- The run namespace's default quota is larger. Raise your own if you set one.
- Two upgrades need a change by hand: remove `SPIRE_RUN_CREDENTIAL_PROXY_MODE` from `runWorker.extraEnv`, because the
  chart sets it now; and if you raised the unit start or init timeout, raise the build lane's record age too, or the
  worker refuses to start. `docs/HISTORY.md` names the setting.
- A specification or plan run now ends at once, with the reason, when its run worker stops.
