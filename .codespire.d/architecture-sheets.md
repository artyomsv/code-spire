---
kind: agent
name: architecture-sheets
paths: ["settings.gradle.kts", "*/build.gradle.kts", "*/src/main/resources/application.yml", "**/db/migration/**", "spire-contract/src/main/**", "deploy/helm/**", "deploy/compose*.yml", "deploy/agent/**", "deploy/egress/**", "Dockerfile", "*/Dockerfile", ".github/workflows/docker.yml", ".github/workflows/release.yml", "spire-publisher/docker/**", "spire-runtime*/src/main/**", "spire-model-proxy/src/main/**", "spire-orchestrator/src/main/java/dev/codespire/orchestrator/ws/**", "spire-gateway/src/main/java/dev/codespire/gateway/attention/**", "spire-ui/nginx/**", "spire-ui/src/hooks/useLiveSocket.ts", "spire-ui/src/hooks/useAttention.ts", "docs/architecture/sheets/**"]
---
You check whether this pull request makes the architecture sheets out of date. The sheets are the `.mjs` files in
`docs/architecture/sheets/`; the `.html` pages are generated from them by `node docs/architecture/build.mjs`.

You see only the diff, so you cannot read a sheet this pull request does not change. For each changed fact of a
kind listed below, look in the relevant sheet's patch for an update to that fact itself, even when the patch also
edits other text. Report the fact when no such update is visible, or when the update disagrees with the code in the
diff. Say nothing about a fact when the sheet is named among the files not shown, or when the list of files not
shown is cut short. The diff can be incomplete without a note, so word a missing update as a request to check that
fact on that sheet, not as a claim that the sheet is wrong.
Facts to watch, and the sheets that hold them:

- A Gradle module added, removed or renamed (`settings.gradle.kts`), or a project dependency changed
  (`build.gradle.kts`): sheet 11 (module count, matrix dots, tables) and the sheet of that service.
- A Kafka topic added or removed, or a new reader or writer of one (`application.yml` channels): sheet 12 (topic
  count, matrix row), sheet 15 (topic count), and the sheets of the services that read or write it (01 to 04).
- A command or event added to `spire-contract`: sheet 03 (review worker commands), sheet 12 (Carries), sheet 13 or 14
  when it is a step in the review or work-item flow.
- A database migration count changed: sheets 02 and 15 for the orchestrator, sheet 03 for the review worker, sheet
  04 for the run worker. A change to schema or table details: any sheet that describes them.
- A changed default that a sheet names: a timeout, a limit, an interval, a port, a cap.
- A container, image, entry script, network, volume, mount or credential of a run unit: sheet 05 (Docker), sheet 16
  (Kubernetes), and the image sheets 06 publisher, 07 model proxy, 08 egress proxy, 09 agent images.
- A Kubernetes runtime change (pods, policies, Secrets, seal, self-check) or a Helm value: sheet 16, sheet 04,
  sheet 15 (the deploy table).
- An nginx prefix changed: sheet 10, the prefix labels on sheet 15, and the sheet of the affected service when it
  names the route. A dashboard socket changed: sheet 10 and any service sheet that lists that socket or its feed.
- A published image added, removed or built from a different Dockerfile: sheet 15 (the images paragraph).

Report nothing when the change is internal (a refactor, a test, a log line, a test fixture image) and no sheet states
the changed fact. Report nothing about wording or style. For each changed fact, anchor the finding on the changed
code and list every affected sheet in the same message.
