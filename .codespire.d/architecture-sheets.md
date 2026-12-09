---
kind: agent
name: architecture-sheets
run: separate
paths: ["settings.gradle.kts", "*/build.gradle.kts", "*/src/main/resources/application.yml", "**/db/migration/**", "spire-contract/src/main/**", "deploy/helm/**", "**/Dockerfile", "spire-publisher/docker/**", "deploy/egress/**", "spire-runtime*/src/main/**", "spire-model-proxy/src/main/**", "spire-ui/nginx/**", "docs/architecture/sheets/**"]
---
You check whether this pull request makes the architecture sheets out of date. The sheets are the `.mjs` files in
`docs/architecture/sheets/`; the `.html` pages are generated from them by `node docs/architecture/build.mjs`.

You see only the diff, so you cannot read a sheet this pull request does not change. Report one finding when the
code in the diff changes a fact of the kind listed below, and the diff does not change the sheet that holds it.
Name the sheet, the fact that changed, and its new value from the code, and ask the author to update the sheet and
run the build. Facts to watch, and the sheets that hold them:

- A Gradle module added, removed or renamed (`settings.gradle.kts`), or a project dependency changed
  (`build.gradle.kts`): sheet 11 (module count, matrix dots, tables) and the sheet of that service.
- A Kafka topic added or removed, or a new reader or writer of one (`application.yml` channels): sheet 12 (topic
  count, matrix row), sheet 15 (topic count), and the sheets of the services that read or write it (01 to 04).
- A command or event added to `spire-contract`: sheet 03 (review worker commands), sheet 12 (Carries), sheet 13 or 14
  when it is a step in the review or work-item flow.
- A database migration: the migration count on the sheet of that service (01 gateway, 02 orchestrator,
  03 review worker, 04 run worker) and sheet 15.
- A changed default that a sheet names: a timeout, a limit, an interval, a port, a cap.
- A container, image, entry script, network, volume, mount or credential of a run unit: sheet 05 (Docker), sheet 16
  (Kubernetes), and the image sheets 06 publisher, 07 model proxy, 08 egress proxy, 09 agent images.
- A Kubernetes runtime change (pods, policies, Secrets, seal, self-check) or a Helm value: sheet 16, sheet 04,
  sheet 15 (the deploy table).
- An nginx prefix or a dashboard socket: sheet 10.
- A new Dockerfile or published image: sheet 15 (the images paragraph).

When the diff does change a sheet, check its new text against the code in the same diff, and report a value that
does not match.

Report nothing when the change is internal (a refactor, a test, a log line) and no sheet states the changed fact.
Report nothing about wording or style. Report at most one finding per sheet; list every fact for that sheet in it.
