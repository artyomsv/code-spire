# Changelog

What changed in each release, newest first. The release writes this file from the fragments in
`changelog.d/` (see `changelog.d/README.md`); do not edit it by hand. Releases up to v0.2.17 are
not recorded here: their notes are on each GitHub Release.

<!-- changelog:releases -->

## [0.5.0] - 2026-12-23

### Added

- **Settings can hold an S3-compatible store for finished builds, with a Test button** (artyomsv/code-spire#673)
  - Settings → General has a new card, "Build storage": Disk, which stays the default, or S3. **The setting is only saved and
    tested for now. Every build still stays on disk, also with S3 selected.** A later release starts to use the bucket.
  - Test writes, reads and deletes one small file and says in words what is wrong, for example that the key needs the right to
    list the bucket. `deploy/README.md`, "Build storage", names the rights.
  - An administrator enters the keys in the app only. They are stored encrypted, and the app shows no more than the last four
    characters of the access key. For another address, bucket or path-style choice you enter them again.
  - Upgrading: there is nothing to set. The order is in `docs/HISTORY.md`, "Upgrading from v0.4.0".
- **Work items show what waits for a build slot, its place in the line, and why** (artyomsv/code-spire#672)
  - An item that waits for a build slot now says so in the list and on its own page, for example "Waiting for a slot,
    3rd of 5". Before, it looked the same as an item that runs. The place is a forecast and can change.
  - When run workers are known and none of them takes factory work, the item says that and names what to check.
  - The head of the Work items list says how many build slots are in use and how much work waits. An open screen follows
    without a reload while its live updates run.
  - All of this starts when a run worker of this version has reported. Until then nothing waits for a slot.

### Changed

- **Builds wait for a free slot in a fair order, and repositories take turns** (artyomsv/code-spire#671)
  - Work for the run worker now waits until a build slot is free. A check goes first, then a build that continues an item,
    then a first build, then a specification or a plan. Inside each kind the repository with the fewest runs in hand goes
    first. Work that waits moves up one kind every 30 minutes. A `/fix` and a run that you start by hand are still sent at once.
  - The bell says when work waits and no run worker with a build slot has reported for 90 seconds. It also names a run that is
    still open 90 minutes after its agent started, or after its own start when no agent did; that run no longer counts
    against the slots (`SPIRE_FACTORY_SLOT_HOLD_LIMIT`, chart value `factory.slotHoldLimit`).
  - A build that is lost when its run worker restarts keeps its slot until the app notices the loss. On Kubernetes that takes
    about 10 to 15 minutes by default. On Docker it can take longer, while the agent of that build still runs.
  - The time limit of a check counts from the moment it is sent, so a check that waited long is not ended early.
  - Upgrading: update the orchestrator before the run worker, then update every run worker in one go. A worker of an older version does
    not report its slots. Once a new one has reported, the slots of an older one do not count, and work can wait although that
    one is free. To go back to an older run worker, stop the new one, wait until the orchestrator has read its last
    message, empty the table `orchestrator.run_worker`, and check after a minute that it is still empty. The commands and the
    whole order are in `docs/HISTORY.md`, "Upgrading from v0.4.0".

### Fixed

- **A repair of a merge conflict no longer fails on protected files the base branch changed** (artyomsv/code-spire#694)
  - When a factory pull request conflicts with its base branch, the merge is now made before the agent starts. The agent
    resolves the conflict and, when the same repair has them, the failed checks. The base's own changes to protected files
    arrive untouched. A repair for land works the same way. When both branches changed the same protected file, a person must resolve the conflict.
  - When conflict marks are found in the result, nothing is pushed. The run then says how many files have them and names
    up to ten, unless the agent itself failed.
  - A handed-over repair of a review says why: it names up to ten of the protected files it changed and
    counts the rest, or says that the merge is not finished.
    What the fixer left is shown also when the build was refused.
  - Recheck tries a failed conflict repair of a review again on the same commit, within the limits of the item. The failed round
    stays visible beside the new one. When the item says that the fixer left a problem open or did not report on its
    work, Recheck starts no other repair of that commit: resolve the conflict by hand or stop the item.
  - Upgrading: let the factory work end first, a conflict repair above all. Then update everything to one version, the
    orchestrator before the run worker. The steps are in `docs/HISTORY.md`, "Upgrading from v0.4.0".
- **A full cluster quota is named at the check step, and a waiting build no longer fills the log** (artyomsv/code-spire#690)
  - When the quota of the run namespace is full, the decision after a build now says so and what makes room: a kept build that is
    approved or removed, or a higher quota. The run page says the same for a build that could not start. Neither is tried again
    by itself.
  - The run worker no longer logs a blocked-thread warning with a stack every 2 seconds while a build or a review runs. It
    still logs one for a thread that is busy for longer than a run may take, and for every other thread.
  - A build that waits for a decision is no longer "stopped" again in the log every 5 minutes. A process of it that still
    runs is stopped as before, and named.
  - `deploy/README.md` says which group the run worker's container needs for the Docker socket, and how to find it.
  - Upgrading: update the orchestrator before the run worker. Once a check has ended with the new quota reason you cannot go
    back to an older orchestrator without a database backup from before the upgrade. The whole order is in `docs/HISTORY.md`,
    "Upgrading from v0.4.0".

## [0.4.0] - 2026-12-23

### Added

- **Set how many factory runs run at once in the Helm chart and Compose** (artyomsv/code-spire#669)
  - `runWorker.buildConcurrency` in the chart, and `SPIRE_RUN_BUILD_CONCURRENCY` in `deploy/.env` for Compose, say how many
    factory runs the run worker does at once. The default is 1. Compose passes `SPIRE_RUN_REVIEW_CONCURRENCY` through too.
  - The chart refuses a run namespace quota that is too small for the review slots, the build slots and one seat sign-in. It
    names each key that is too small and the smallest value that fits. It compares only values such as `14`, `500m`, `5Gi`
    and `512Mi`. `deploy/README.md`, "Several builds at a time", says what to add for one more slot.
  - Upgrading: a chart install with a higher `reviewConcurrency`, `runs.requests` or `runs.disk.size`, or with a lower quota,
    may now fail to render until the quota is raised. `reviewConcurrency` must be a whole number of at least 1.
  - The chart refuses the slot numbers and the worker's thread pool sizes (`SMALLRYE_MESSAGING_WORKER_..._MAX_CONCURRENCY`)
    in `runWorker.extraEnv`. Do not put them in `extraEnvFrom`: the chart cannot see them there.
- **One run worker can do several factory runs at the same time** (artyomsv/code-spire#668)
  - `SPIRE_RUN_BUILD_CONCURRENCY` says how many specifications, plans, builds, `/fix` runs and checks one run worker has in
    hand at once. The default is 1, as before. Reviews keep their own number and never wait behind a build. Give the
    Docker host or the cluster's quota room for the extra builds first.
  - A run worker that stops takes no new build and no new check. The next worker gets them. A stop still loses the running
    builds, so update the worker when no build runs.
  - Upgrading: with the shipped pool settings `SPIRE_RUN_SHUTDOWN_BUDGET` must now be below 53 seconds, or the run worker
    refuses to start. Lower a higher value first.
- **Enter an API key once for reviews and agent runs, and give it a monthly budget** (artyomsv/code-spire#681)
  - **Settings → AI providers** replaces the two pages for models and build keys. Each provider lists its keys. Old links
    still work. One key can pay for reviews and, at the vendor's own address, for agent runs. A review uses the keys of its
    provider in turn, and an agent run uses the keys of its vendor in turn.
  - You can replace a key in place. The app tests the new key before it saves it, and the key keeps its history.
  - Reviews and agent runs use a key only at the address it was accepted at. If you change the address of a provider, its
    keys wait, and its reviews are refused until a usable key passes **Check** at the new address or you enter a new one.
    **Check** sends the stored key to the new address, so make sure that the address is right first. If you set the old
    address back, the keys still accepted there work at once.
  - A key can have a budget in USD and a reset day. The app stops using the key when it has spent the budget, and starts
    again on the reset day or when you raise the budget. A review or run with no other usable key is then refused. Calls
    that already run can go over the budget. The app does not count calls with no known price, or what the key spends
    elsewhere.
  - A subscription seat shows the usage and the reset time that its vendor last reported.
  - **Before you upgrade:** back up the database and its encryption keyset, because you cannot go back without the backup. Stop
    every orchestrator, start the new one, then update the review workers and the run workers.
  - **After the upgrade** read the log of the orchestrator's first start and open Settings → AI providers. Enter a key again
    that could not be read. If the log names a key that is switched off, switch it on to use it. Check or replace a refused
    key. If one key is stored twice, each copy has a budget of its own: split it, or remove one copy.
  - Your keys are shared at once: a review key at the vendor's own address can now pay for builds, and a build key for
    reviews. A build key saved with another address no longer pays for builds.
  - Switch off a key whose account has no credit left: it stays available, and each review that gets it fails.
  - Spending from API reviews before the upgrade is not counted for a key, so a first budget can allow too much in that month.
  - Scripts: add a key with `POST /api/llm-providers/{id}/keys` and replace one with `PUT /api/llm-providers/{id}/keys/{keyId}`,
    both with the provider's address as `baseUrl`. Check one with `POST /api/llm-providers/{id}/keys/{keyId}/check`, with
    `baseUrl` and `secretVersion`. The old calls for this no longer work.

### Fixed

- **The repair of a failed check finds errors that are far from the end of the job log** (artyomsv/code-spire#663)
  - With Review on auto, the factory handed an item over although the failed job named its error, because it read only the
    last 100 lines of the log. It now reads much further back, looks only at the failed steps when the log marks them, and
    also uses the file and line of GitHub's error annotations on the check.
  - When the failed checks give a repair nothing to work on, the reason now tells checks that could not all be read, or were
    too many, from checks that name no file and line or test.
  - An administrator can set how much of each log is read (Settings → General, "CI log limit", 256 KiB by default). The work
    item warns when a log is longer, and shows the size of the largest one when it is known.
  - Upgrading: roll the orchestrator (migration V157). Recheck an item that was handed over before this version.
- **The factory repairs a pull request that conflicts with its base while its review waits** (artyomsv/code-spire#664)
  - A pull request that conflicts with its base branch could wait for checks that never started. With Review on auto, in a
    repository whose reviews wait for checks, the factory can now merge the base branch and resolve the conflict. The same
    run also repairs the failed checks whose error it found.
  - An item whose review still waits for checks is picked up without a Recheck. Recheck one that was handed over.
  - When the repair run fails, or a limit keeps it from starting, the reason names the conflict.
  - With another Review mode, and on a pull request the factory did not make, the wait now says that the pull request
    conflicts, once GitHub has reported it.
  - A conflicting pull request with no checks at all can wait about 5 minutes longer for its review.
  - Upgrading: roll the orchestrator (migration V158).
- **Retry build no longer runs beside a late check of the same build** (artyomsv/code-spire#667)
  - A retried build, the next step of a plan and a delivery now end a check that still runs on the same kept work
    before they start. A check that arrives late is not started, and it answers "could not run".
  - Only one build at a time can start from the same kept work, and none can while that work is being pushed. A build that
    is too late, or that cannot end the check within about 3 minutes, does not start. It fails with
    `RUNTIME_UNAVAILABLE` and the detail `held_build_in_use`. A cleanup that has already begun is finished first, which on
    Kubernetes can add a minute.
  - A check that is stopped for another user of the kept work, or because the build was held or cancelled, says "could not
    run" and not that it failed.
  - On Kubernetes each check has its own credential Secret, so the cleanup of an old check cannot take the
    credential of a new one.
  - Upgrading: stop the old run worker before the new one starts, when you can. An old one does not follow these rules.

### Security

- **An API key is never inside the agent of a run, builds included** (artyomsv/code-spire#662)
  - Every run now keeps its model credential in a separate proxy container by default. Before, on Docker,
    a build had its API key in the container that runs the agent's code.
  - A run on an API key that would have no such proxy is refused. A run on a subscription seat is not refused for this,
    except a review of a fork.
  - With the default egress mode a Docker build still downloads packages, and a repository's list of sites, or every site,
    keeps working. Specification and plan runs on Docker that use the model
    proxy now reach only the model.
  - **Before you upgrade the run worker on Docker:** update the orchestrator first. Make sure that the worker's host has, or
    can pull, the model proxy image, because builds need it now too. If you build the images yourself, build
    `spire-model-proxy`. Remove `SPIRE_RUN_CREDENTIAL_PROXY_MODE` from your settings if it is `REVIEWS` or `OFF`.
  - The compose files ignored `SPIRE_RUN_EGRESS_MODE` before and use it now, so check it in `.env`. `off` refuses each run on
    an API key. `enforce` stops package downloads, unless the repository has its own internet setting.

## [0.3.6] - 2026-12-22

### Fixed

- **With Review on auto, the factory can repair failed checks that stopped the review**
  - When the review of a factory pull request was skipped because of failed checks, an item whose Review is `auto` can
    start a repair build on the same branch, within the item's limits. With Review `approve` the factory starts no
    repair build.
  - The repair gets a short diagnostic from a failed check when one is available. When no failed check has one, no
    repair starts and the item waits for a person.
  - When the fixer reports an unrepaired check, or its report is missing or detected as incomplete, that build is not
    pushed. The item returns to Review with a reason and a Stop action.
  - The round history tells check rounds from finding rounds, and shows failed checks by number, without job names or
    log text.
  - Upgrading: roll every run worker together with the orchestrator (migration V156). An older run worker does not say
    that a fixer's report is incomplete, so an incomplete repair could be pushed.

## [0.3.5] - 2026-12-21

### Added

- **Viewers and administrators can filter Work items by repository and share the view**
  - Choose **Repository** on Work items to see each repository with a work source, even if
    its sources are disabled or it has no items. Choosing one or returning to **All repositories**
    keeps the status and starts at page one. Repositories with the same name show their forge type,
    and their forge host when the type is the same too. Only administrators can access work source settings.
  - Pass the repository key as `repo` to `GET /api/work-items` to limit rows, totals and workflow
    counts to that repository. Counts include every status even when the current filter matches nothing.
  - Work items links preserve the repository, status and page. Refresh and live updates keep
    the list and the Needs you banner focused on that repository.

### Fixed

- **Idle work items no longer delay tracker comment checks**
  - The factory skips ineligible items with no outstanding work before filling each
    polling batch. Items with pending approvals, ongoing work or open pull requests
    still receive checks on supported trackers.
  - GitHub scans skip individual issue and timeline checks for known idle items when
    the issue list rules out all mapped labels and the stored decision still applies.
    Scans still read each list page and verify new issues, possible matches and
    uncertain labels. A later scan can pick up a qualifying label if delivery fails.
  - Comments posted while an item was idle no longer interrupt a later approval.

## [0.3.4] - 2026-12-21

### Added

- **With Review on auto, the factory fixes what blocks its pull request and asks for a new review** (artyomsv/code-spire#623)
  - When the review of a factory pull request holds it, an item whose Review is `auto` now builds one fix
    on the same branch, verifies it, pushes it and waits for the next review. The loop ends when nothing
    blocks at the repository's "Block approval at" level, and the item goes on to land.
  - Each round fixes every open finding, the blocking ones first, so no finding is left for a person. As
    rounds go on, the repository's severity ladder lets fewer findings block, so the loop comes to an end.
  - An item limit, a failed fix run, a stop, or a blocking finding the fixer judged wrong hands the item
    to you. A judged-wrong blocking finding pushes nothing; its reason is shown under the Review step. A
    judged-wrong lesser finding is skipped: the rest of the fix is pushed.
  - The work item page lists each round: the head it fixed, its run, its verify, and what still blocks.
  - A `/fix` on a pull request the factory is fixing is refused until the next review is in. A `/fix` that
    was first is waited for; if it pushes, the item is handed to you. A person who pushes to the pull request
    takes it over, as before.
  - An item handed to you from a review fix keeps its pull request open. Fix the findings by hand, or use
    Stop on the work item page.
  - Other Review modes keep the earlier behaviour: a blocking review waits for a person.
  - Upgrade: the orchestrator migration V152 adds the table `work_review_fix`.

### Fixed

- **A review that waits for checks now waits for required checks that have not reported yet** (artyomsv/code-spire#627)
  - With "Start review: After checks finish", a required check that had not reported yet was not
    counted, so a review could start while it still ran. It is now counted as pending. If it never
    reports, the review starts after 60 minutes, does not approve, and names the missing checks.
  - New setting under "After checks finish": "Wait for required checks" (the default) or "Wait for
    all checks", which also waits for optional checks such as a code scan.
  - The Reviews list says which checks its numbers count: required checks or all checks.
  - The reviewer account's token must be able to read the target branch's rules and protection;
    if it cannot, the bell shows that the checks could not be read, and the review starts after 60
    minutes without approving. The same holds for a branch that requires a workflow: its checks
    have no names before they report.

## [0.3.3] - 2026-12-21

### Fixed

- **A plan step that touches a protected path no longer fails the whole work item** (artyomsv/code-spire#629)
  - Plan and step prompts now name the repository's protected paths, and the plan decision flags a
    step that names one. Even under `plan: auto` such a plan waits for a person.
  - When the push gate refuses a step, the item opens a decision instead of failing: Retry the step
    without the blocked paths, Deliver the accepted steps, or Stop. The decision does not expire.
  - Retry is offered only while one build run and one step of the step limit are left for each step
    that remains, and while every step left fits in a build prompt with the current protected paths.
  - A supplied task is checked with the protected paths of the policy its registration stores.
  - A partial pull request names the refused step, the steps not built, the blocked paths and the
    operator actions. The step list shows the refused step as refused and later steps as omitted.

## [0.3.2] - 2026-12-20

### Fixed

- **An approval stays valid after a ticket scan or an unrelated settings save** (artyomsv/code-spire#619)
  - An open decision of a work item was refused as stale after any later event, such as a ticket scan
    or late usage accounting, and the item stopped. Such events no longer void the decision.
  - A change to what the decision binds still requires a new decision: the policy, the tracker account,
    the people who may answer on the tracker, or the applied labels and who applied them.
  - Renaming the source or the account no longer voids a decision.
  - When the policy, the authority or the labels change while a verify result waits, a new verify
    decision opens for the same build. Before, the item stopped and the build was lost.
  - After a refused answer the dashboard names the reason and offers the replacement decision.
- **GitHub scans can recover missed labels beyond the first 100 open issues and pull requests**
  - Scans now continue when GitHub links to the next page by repository ID, even if the current
    page contains only pull requests.
  - When a scan reports `scan_unavailable`, look for the source UUID in the orchestrator logs.
    One warning identifies the failed scan step and includes a safe reason or an evidence failure code.

## [0.3.1] - 2026-12-20

### Added

- **A build whose checks did not run can be accepted unverified and go on** (artyomsv/code-spire#615)
  - A work item whose build setup has no check commands used to wait at the verify decision with only
    Retry build and Stop, and a retry gave the same result. The decision now offers **Accept
    unverified** to an administrator, with a required note: the next plan step builds, or the pull
    request opens, and no new build runs.
  - The result stays "not checked". The item's history and the pull request say that the build was not
    verified, who accepted it and why.
  - A failed check cannot be accepted, and a build whose commits are gone cannot either. A ticket
    command cannot accept: it carries no note.
  - Retry build is not offered when the item has no check commands, because a new build would stop
    unverified again. A plan or build decision now says so before anything is built.
  - A decision that was open before the upgrade can be answered with Accept unverified. An older
    version does not know an acceptance and will not deliver that build, so do not roll back after one
    was given.

### Changed

- **With no check commands and verify on auto, a work item no longer stops** (artyomsv/code-spire#615)
  - A repository with no check commands used to stop after every build and wait for a person. When the
    profile sets verify to `auto`, the item now goes on by itself: the next plan step builds, or the
    pull request opens. The build stays "not checked", and the history and the pull request say so.
  - With verify on `approve` a person is still asked. A failed check, a missing tool or a time limit
    still stops in every mode.
  - A decision that is already open stays open: answer it once with **Accept unverified**.

## [0.3.0] - 2026-12-19

### Added

- **Choose what the agent may open on the internet**
  - Each repository can say what the agent that writes its code may open on the internet: as installed, off, a list of hosts,
    or every site (Repositories → Factory → What it may open). It covers fixes, manual runs and builds. Reviews,
    specifications and plans never get it.
  - An approval shows the setting and covers it. After a change, a plan the factory
    wrote and that still waits must be written again; a task copied from its ticket keeps the setting its decision shows.
  - The run page lists the sites a run asked for, and says which were opened, refused or not reached.
  - On Kubernetes, `runWorker.runs.egress.agentCidrs` lets a listed host on a private address, such as your own package
    registry, be reached. The default quota of the run namespace is now 14 pods, 17 CPUs and 18 GiB.
  - Upgrading: roll every run worker before the orchestrator, and stop the old orchestrator before the new one starts.
- **A repository's internet setting now covers its check commands**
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
- **Plan steps, Retry build and land fixes run on Kubernetes**
  - A run worker on Kubernetes runs every build of a work item: the first one, a later plan step, "Retry build" after a
    failed check, and a land fix.
  - A build that continues reads the disk of the build before it, in its clone only. One work item holds two build
    disks at most; a build that continues needs no more quota than a first build.
  - With storage that is tied to a node, the new build runs on the node that has the old disk.
- **Specification and plan runs now work on Kubernetes**
  - A Kubernetes run worker now writes a ticket's specification and plan.
  - If a Docker run worker runs beside it, set `runWorker.buildLane: "off"` on the Kubernetes one. Without it, the two
    share the builds: a later step cannot read a build that the other one holds, and a running check can end as
    "could not run".
  - The run namespace's default quota is larger. Raise your own if you set one.
  - Two upgrades need a change by hand: remove `SPIRE_RUN_CREDENTIAL_PROXY_MODE` from `runWorker.extraEnv`, because the
    chart sets it now; and if you raised the unit start or init timeout, raise the build lane's record age too, or the
    worker refuses to start. `docs/HISTORY.md` names the setting.
  - A specification or plan run now ends at once, with the reason, when its run worker stops.
- **The chart is ready to run the factory on Kubernetes**
  - With the run worker enabled, the chart now names the agent image by itself: the registry's image at the chart's
    version. Before, a deployment that set none got an image with no version, which Kubernetes runs refuse. An image
    that you set stays.
  - The run worker's startup check now looks at storage. Its log names the storage class a build's disk gets. On a
    cluster that has no default storage class it logs a warning: reviews still run there, but `/fix` and builds find no
    disk.
  - The chart refuses a quota that has no room for one build and its checks, unless the build lane is off.
  - A build's checks run on network and block storage too (Longhorn, a cloud's block storage).
  - deploy/README.md gains "Which storage class", "Slow storage" and "Looking after builds on the cluster", and
    docs/HISTORY.md one upgrade note for the whole feature.
- **Build work items on Kubernetes**
  - A work item's first build runs on a Kubernetes run worker. The build ends at a checkpoint, and then nothing of it stays in
    the cluster but one small disk with the agent's work: no pod and no credential. The work is pushed when you approve it,
    also after the run worker was restarted.
  - Work that can no longer be published is deleted after 7 days, on Docker too (`SPIRE_RUN_HELD_RETENTION`; `0` keeps it
    for ever). After the upgrade this removes the kept workspaces of builds that ended more than 7 days ago.
  - On Kubernetes the default quota of the run namespace now also counts disks: 13 of them and 26 GiB. On storage that is
    tied to one node, a waiting build is lost with its node; network storage keeps it.
  - Upgrading: roll the run worker with its new publisher image. A deployment that sets its own quota raises it.
- **A fix from a review comment now works on Kubernetes**
  - `/fix` and manual runs now work on a Kubernetes run worker. The agent's work waits on a disk, and a separate pod checks and
    pushes it after the agent has stopped.
  - While the agent works, the cluster holds no credential that can push. The clone uses the same token, so its Secret is
    deleted as the agent starts, and the run stops if that fails.
  - Such a run needs storage: 2 GiB from the cluster's default storage class. Set `runWorker.runs.disk.storageClass` if your
    cluster has no default class, or has two.
  - If you replaced `runWorker.runs.quota` as a whole, add `persistentvolumeclaims` and `requests.storage` to it.
  - If you set the record age of the build lane yourself, raise it to 5400000 ms, or the run worker refuses to start.
    `docs/HISTORY.md` names the setting.
  - A Codex run that OpenAI refuses now says why on the run page, instead of only "no output".
  - Update the publisher image together with the run worker.
- **A work item now reaches a pull request on Kubernetes**
  - A Kubernetes run worker now checks a work item's build with the repository's check commands (verify). A build that
    passes is pushed, and its pull request is opened.
  - The check commands have no internet access on Kubernetes while the repository has no internet setting. A command
    that downloads packages fails there. On Docker nothing changes.
  - Do not run two Kubernetes run workers that build in the same run namespace. One can stop the other's check.

### Changed

- **GitHub requests take less room on the dashboard**
  - The GitHub requests block is now one small card at the end of the dashboard: one line with a thin bar for each
    account's rate limit, beside the five request types sent most. "Show all" opens the full table by account.
- **A delivery's permit can last longer than 30 seconds**
  - An approved delivery gives its publisher a permit to push. It lasted 30 seconds, which a publisher that starts as a
    pod on Kubernetes cannot meet. Its lifetime is now a setting of the orchestrator,
    `SPIRE_WORK_PUBLICATION_PERMIT_SECONDS` (30 to 3600). The default stays 30.
  - The Helm chart sets 300 when it deploys the run worker (`factory.publicationPermitSeconds`).
  - A push may still land this long after an item lost its authority, where a started publisher cannot be stopped.

### Fixed

- **A stopped work item no longer keeps its build for ever**
  - When you stop a work item at a gate, or its build fails for good, the run worker is now told. The build that waited
    shows Cancelled, and its workspace is removed after the retention (`SPIRE_RUN_HELD_RETENTION`, 7 days). Before, it
    stayed ready, and kept its volume or its claim, until the ticket was closed.
  - A land fix that is handed to the operator ends its unpushed build in the same way.
  - After a merge or a close, the orchestrator no longer sends a build that was replaced by a retry or a later step the
    same message every 5 seconds for ever.
  - Items that were stopped before the upgrade are not told: close their tickets to release their work.

### Internal

- The migration of the agent internet setting was V148 on the development branch, and master took that number for
  another change. It is now V149. No released version held the old number.

## [0.2.22] - 2026-12-19

### Added

- **Settings and the bell show when a GitHub account nears its rate limit**
  - Settings → Accounts shows how many GitHub API requests each account has left and when the limit resets.
  - The attention bell warns when an account has less than 10% of a rate limit left, and when GitHub refused a request
    for a limit. Both warnings clear by themselves. The mark is `spire.forge-api-usage.low-percent`.
- **The dashboard shows GitHub requests and each account's rate limit**
  - A new block on the dashboard shows, for each GitHub account, how much of GitHub's rate limit is used and when it
    resets, and the request types the deployment sent in the chosen period. The numbers are GitHub's own.

### Fixed

- **Open work items no longer use up the GitHub rate limit**
  - With open work items, the orchestrator sent one GitHub request for each of up to 20 items every 30 seconds, also
    when nothing happened: about 2,400 requests an hour on the factory account, of the 5,000 GitHub allows. It asked
    each tracker whether it polls for comments, and asking cost a request. GitHub and GitLab never poll, so they are no
    longer asked. Jira Cloud works as before.

## [0.2.21] - 2026-12-19

### Added

- **GitHub API requests are counted and each account's rate limit is read**
  - The orchestrator and the review worker count every request they send to a GitHub API, by account and request type,
    and keep the rate-limit numbers GitHub reports for each account. `GET /api/usage/forge-api` returns both; the
    dashboard block follows in a later release.
  - Upgrading: one migration adds three tables. Roll the orchestrator before the review worker.
- **A failed agent run names the vendor's request ID**
  - The failure detail of a run ends with the request ID of its last model call, which the vendor's support asks for.
    It needs the new model proxy image and the new run worker; with only one of them, the ID is left out.

### Fixed

- **A failed agent review shows the error the agent reported**
  - The review page named only a code such as `HARNESS_EXIT_NONZERO`. It now also shows the detail of the failed run.
  - A Codex run that fails after the agent already produced output now keeps the error Codex reported, for example a
    prompt that OpenAI flagged. Before, the run said only `exit 1`.
  - A failed Codex run also names its Codex session ID, so you can give it to OpenAI in a report.
- **A refused or failed reply no longer shows as responding forever**
  - A reply the bot was refused or failed to answer (a closed pull request, a spending cap, a failed harness run)
    kept the "responding…" mark on its finding. The review page now ends it and shows "Not answered" with the reason,
    for replies already stored too.

## [0.2.20] - 2026-12-17

### Changed

- **A review gets stricter about what it posts each round, so a pull request ends in fewer rounds**
  - Round 1 posts every finding. From round 2 a new finding is posted only when it is a Blocker, or a Major on a line changed
    since the last review, and only Major and above block. From round 4 only a new Blocker is posted; a Major still open
    from an earlier round blocks until it is settled.
  - Two repository settings choose these rounds: "Only Major and above block from round" (now 2 by default, was 3) and the
    new "Only Blockers block from round" (4 by default).
  - A finding in a document, such as a runbook or a README, is posted in the first review only and does not block approval,
    except a security Blocker. Turn on
    "Documents can block approval" in the repository's settings to change that.
  - An approval says that no further push is needed.
  - Findings that were not posted are counted in the review and shown on its page under "Not posted".
  - The round limit in Settings → General is removed. A limit of 0 (never) is kept for every repository.
  - Upgrade: roll the review worker before the orchestrator. A Major threshold of 3 becomes 2, also where you chose 3: set it
    again if you want it. A repository with its own review prompt does not get the new rule that lost user data is a
    Blocker.

### Removed

- **The last of the round limit's hold is removed**
  - Since v0.2.18 the round limit posts Blockers and Majors and holds nothing. In v0.2.18 and v0.2.19 the orchestrator
    still held a post from an older review worker as a Comment and kept a factory land waiting on it. That guard is now removed, and
    a migration drops the two columns the hold used.
  - Upgrade: stop every running orchestrator before the new one starts (no rolling update this time). The migration
    drops a column that every orchestrator up to v0.2.19 reads, v0.2.19 included. From before v0.2.18, also roll the review worker first.

### Fixed

- **A review's agent counts no longer appear under the "Rule files" heading**
  - A review run as separate agents printed its "Agents: …" line under "Rule files:", even when no rule
    file was named. The agents now have their own "Agents" heading in the review body.
- **The What's new dialog opens in the center of the window**
  - The dialog opened at the top of the page with its first lines cut off. It now opens in the center.

## [0.2.19] - 2026-12-16

### Changed

- **A re-review after a force push still limits new findings to the changed lines**
  - After a force push or a rebase, the reviewer could not tell what changed since the last review. It posted every new
    finding, wherever it was, and the model read the whole pull request again. It now compares the pull request's own
    changes as they were reviewed with its changes now, and limits new findings to the lines that differ. The note under
    the review says "compared through a force push".
  - On an API review the model reads only the changed parts; on a harness review the agent still reads the whole change.

### Fixed

- **A reply saying a finding is fixed no longer closes it as declined** (artyomsv/code-spire#569)
  - When a person answered a finding with "Fixed in `<commit>`", the reviewer could record the finding as declined. A
    declined finding is not checked again, and a new finding like it is dropped.
  - Such a reply now leaves the finding open, and the next review checks the code. Findings declined before this
    release stay declined.
  - Upgrade: roll the review worker before the orchestrator. An older worker posts the reply's `DECISION: fixed` line
    in the thread as text.
- **A review run on Kubernetes no longer starts with a failed git command**
  - On Kubernetes the agent's first git command was refused as "dubious ownership", so it retried, and the review
    body said the Git command had failed. The run worker now tells git to trust the cloned work tree.
  - Upgrade: roll the run worker.

## [0.2.18] - 2026-12-16

### Added

- **A "What's new" dialog after an upgrade, and a changelog page in the top bar** (artyomsv/code-spire#570)
  - After an upgrade each operator sees once what changed since the version they last saw.
  - The changelog page lists every release recorded from this version on.

### Changed

- **At the round limit the reviewer posts new Blockers and Majors and holds nothing** (artyomsv/code-spire#569)
  - From the round limit a new Blocker is posted anywhere, and a new Major on a line changed since the last review.
    Other new findings are counted in the summary and no longer listed.
  - Posted findings block at the repository's "Block approval at" level. The limit no longer holds a review as a
    Comment, raises no attention item, and no longer keeps a factory land waiting.
  - Upgrade: roll the review worker before the orchestrator. Migration V144 clears the old hold columns.
