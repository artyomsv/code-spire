# Changelog

What changed in each release, newest first. The release writes this file from the fragments in
`changelog.d/` (see `changelog.d/README.md`); do not edit it by hand. Releases up to v0.2.17 are
not recorded here: their notes are on each GitHub Release.

<!-- changelog:releases -->

## [0.10.0] - 2027-01-02

### Added

- **Give each check of a build its own tools, such as a JDK, Maven or Node**
  - **Repositories → Factory → How it builds** has one line for each check. A check can have its own tools and then runs in an image with
    only those. A check without tools runs in the agent image, as before, so nothing changes until you pick one.
  - You can pick JDK 17.0.21.1, 21.0.13.1 and 25.0.5.1 (Temurin), GraalVM Community 21.0.2, Maven 3.9.16, Gradle 8.14.9 and 9.9.4, the
    Kotlin compiler 2.5.0, Node 22.24.0 and 24.24.0, Yarn 4.19.0 and pnpm 12.31.0. The form warns about GraalVM, which has none of the
    later security fixes, and about the npm of both Node versions. You can still pick them.
  - **Update the orchestrator and all run workers before somebody picks a tool.** An old orchestrator sends such a check to the agent image
    and does not say so. With only old run workers the check does not run, and the build is not verified.
  - On Kubernetes a check with tools needs a registry, selected under **Settings → Image registries**. On Docker you can do without one.
  - The run worker must reach `ghcr.io` and `pkg-containers.githubusercontent.com` over HTTPS. It uses no HTTP proxy for this.
  - **Approve waiting plans before you save a build setup.** A specification or plan that the factory wrote before the save starts no build
    after it: readmit that item. When its plan still waits for approval, stop the item first.
  - The plan decision lists the checks, and the Verify step shows what happened to each one.
- **Save the logins of your image registries and pick one for the images of checks**
  - **Settings → Image registries** is a new page for administrators. Add a registry with its address, path, user name and secret, and press
    **Test**. A saved secret is encrypted and never shown again. The first registry is selected by itself as the place
    for the images of checks. When you delete the selected one, select another.
  - **Test** saves and reads a very small image from the orchestrator. It does not test the run worker or the nodes of a cluster.
  - The registry must use HTTPS with a certificate that the app trusts.
  - You need a registry only when a check has tools of its own: on Kubernetes always, on Docker when you want one.

### Fixed

- **The login for Docker Hub is sent under the address that Docker expects**
  - On Docker, with `SPIRE_RUN_REGISTRY_HOST` set to `docker.io`, the run worker gave its login to the daemon under a name that a daemon
    with the containerd image store does not use. The daemon then asked with no login, and a private image could fail. The new
    address was tested, but no private image was pulled.
- **Maven and Yarn can download when a repository has a list of hosts or open internet**
  - With **What it may open** set to a list of hosts or to open, Maven 3.9 or later and Yarn 2 or later did not use the proxy of the run. They
    timed out, in the checks and for the agent. They now get the proxy in the way that they read it.
  - A command that replaces `JAVA_TOOL_OPTIONS`, and does not add to it, loses this for Maven. Yarn now asks a registry on `localhost` through the proxy too.
- **Recheck can resume automatic review after a check repair made no commit** (artyomsv/code-spire#849)
  - An administrator can now use **Recheck and resume** when a repair of failed checks ended with no commit and told which checks are left.
    The app must know the cost of that repair, and nothing of the item may have been pushed or started since. Review must be automatic, and
    the pull request must still be open on the same commit.
  - It gives no extra repairs. A new repair starts only when the checks still need one and the limits of the item allow it.
  - It does not work for such a repair from before the update.
  - The page now says why **Recheck and resume** was refused, when it knows the reason. Otherwise it shows the HTTP status.
- **A posted review is saved when another update arrives at the same moment** (artyomsv/code-spire#855)
  - Two updates of one review at the same moment could undo the saving of its posted result. Now the verdict and the comment links are saved
    too. This was seen only in tests.
- **A delivery waits when its publisher image must be downloaded again** (artyomsv/code-spire#741)
  - Only on Docker with builds in an S3 store: when the publisher image is gone from the host, the run worker downloads it first and then
    delivers the approved build. Before, the item could stop because its permit ended.
  - The download can take up to 10 minutes. Nothing is built again. When the download fails and the image is still missing, the delivery
    fails and nothing is pushed: check the image name and the registry login on that host.
- **When a repair reads the log of a failed GitHub job, it now starts at the beginning** (artyomsv/code-spire#857)
  - On GitHub a repair now reads the log of a failed job from the start, up to 16 MiB. Before, it read the last part, 4 MiB when not set.
  - **If you saved a CI log limit, clear it in Settings → General.** It counts from the start now, so a small one can miss the error.
  - The repair agent gets up to 16 failed tests and up to four other errors for each job.
  - A very long or slow log can still be read only in part. The work item can warn when a log was longer than the limit.
    With more than 12 failed jobs it can read no log at all, and the item then waits for you.
- **A Codex review that the safety filter refused can restart once** (artyomsv/code-spire#824)
  - When Codex refuses the prompt of a harness review, and the model proxy confirms it, the review can restart by itself, at most once for each commit.
    The automatic restart of failed reviews must be on, and its time and count limits come first. The restart is a new paid run.
  - The review page names the cause and says how to try again: comment `/review` on the pull request, or an administrator selects **Re-run**.
  - A refusal that the proxy cannot confirm is an ordinary failure and does not restart by itself.
- **Saving an unchanged repository policy keeps open decisions valid** (artyomsv/code-spire#776)
  - Saving a repository policy without a change no longer makes its open decisions invalid.
  - When you approve a land decision after the policy, the permissions or the labels changed, you can get a new decision for the same commit,
    if it may still land. Before, the item stopped. Plan and review decisions still stop. The page warns about such a change before you answer.
  - An administrator can use **Recover land** on an older item that stopped for this reason. It merges nothing.
  - When the pull request now targets another base branch, land stops and waits for you.
- **An idle item can complete after its ticket is closed, also after a merge by hand** (artyomsv/code-spire#850)
  - When a ticket is closed outside the factory, its item can become **Completed**. The item must be idle, with no open work, and each of its
    pull requests must be merged or closed. Before, a pull request that was merged by hand kept it open.
  - A later scan looks again at an item whose closed ticket was seen but that could not complete yet, also from before the update. An item with a merged pull request cannot be admitted again.
  - The item page shows which pull requests were merged and which were only closed.

### Internal

- The check tools use the second build of their base image. It has `libatomic1`, so a repository that pins pnpm 11 can be checked with
  the tool pnpm 12.
- Pull the image of a check with a login of its own, on Docker and on Kubernetes, and tell an image that did not come from a check
  that failed.
- Add the code that makes a check image from published tool layers and saves it in an image registry.
- Make the image of each check that has tools in the run worker, and run the check there. It is saved in the selected image registry, or
  loaded into the Docker daemon when there is none. Without its image a check does not run, and the result is not verified
  (`check_image_unavailable`, or `timed_out` when the time limit ends first). A run worker of an older version refuses such a check.
- Add the recipes of the check tool images, the rules that each image must meet, and the workflow that publishes them.
  The base and 12 tools are published, for amd64 and arm64, and signed.
- Add the catalog of check tools and the rules for a list of tools. It names 12 published tools by digest.
- Keep the tools of each check in the build setup, and bind their images to the approval of a plan.
- Add the table, the encryption and the settings API for the logins of image registries.

## [0.9.4] - 2026-12-31

### Changed

- **Failed checks run again at most once for each commit, before a repair is paid** (artyomsv/code-spire#775)
  - With automatic review and with automatic restart of skipped reviews, failed GitHub Actions jobs that can run again do so, at most once
    for each commit of the pull request. The app then waits for them. When all pass, the review goes on and no repair is spent. A second
    try of the same commit does not happen, also not after Recheck or a restart. It needs the token right "Actions: Read and write", as before.
  - A job starts no repair when its log shows only an outside cause: a failed download, a lost runner or a time limit. When its log or
    GitHub names a place in the code or a failed test, a repair can start. When only jobs with an outside cause are left, the item waits for a person.
  - When a repair corrected the code and only jobs with a known outside cause are left, the correction is pushed, and the new commit must
    pass its own checks. When the repair also merged the base branch, it waits for a person.
  - The item page lists the checks that are left, by name or by number, with the cause when it is known.

### Fixed

- **A new outage of the tracker gets its own two hours** (artyomsv/code-spire#829)
  - A build or a delivery waits up to two hours for a tracker without an answer. The two hours start again when three hours or more lie
    between two failed reads, and after a restart of the app.
- **A specification or a plan tries again after a short fault** (artyomsv/code-spire#832)
  - When a run that writes a specification or a plan ends with a fault that can go away, the app tries again by itself: the first time
    after about one minute, the second time after about five minutes. Each phase has two such tries. The item holds no slot while it waits.
    Each try can cost money. There is no try when a limit of the item is reached, when the cost of the run is not known, or when the run
    had too little memory.
  - On Kubernetes the app asks the image registry up to two times more after a short fault. The waits between these tries are two seconds in total at most.
  - When an image cannot be read, the run page says what kind of fault it was. It says "missing" only when the registry said so.
  - The work item page links the runs that wrote the specification and the plan since the item last started, with the result, the tries
    used and the earliest time of the next one.
  - An item that already waits after such a fault does not start again by itself.
- **Each run worker stops using the secrets of a finished build in its log filter** (artyomsv/code-spire#739)
  - A run worker keeps the secrets of a build in memory to hide them in its log. With several run workers, the others now drop them too,
    when they next see in the database that the build was released. Before, they kept them until a restart.
- **A job log that stops half way is read a second time** (artyomsv/code-spire#747)
  - When the text of a job log takes more than five seconds after GitHub started to answer, the app asks once more, if there is time.
    Before, a repair could wait for a person because of it. A very large log on a slow connection can fail both times.
- **A failed status with a description can start an automatic repair** (artyomsv/code-spire#827)
  - Some tools report a check as a commit status with a short text, for example the check for the order of database migrations. With
    automatic review, such a failed status can now start a repair, also when no job failed. Failed jobs beside it can still run again first.
  - This holds for each failed status with a text that counts for the review, also a coverage report. A repair costs a paid run. To leave
    such a status out, name the required checks of the branch on GitHub and choose "Wait for required checks" in the repository settings.
    When the branch has no required checks, all checks count.
  - When such a status fails while a land approval is open, the app can withdraw the approval and start one repair for that commit, within
    the limits of the item.
  - A clash of migration numbers is repaired on the merged base branch: the migrations of the pull request get new numbers.
  - After such a repair a land approval opens only when the checks that count pass and a new review is clear. A check that never reports keeps the
    item waiting.
- **A failed message is kept when the database is away** (artyomsv/code-spire#812)
  - A message that could not be processed is shown in Settings → Dead-letter. When the database is away at that moment, the app now tries
    every five seconds to store the message. Before, it was lost. Replay it there when the database is back.
  - The same failed message no longer appears twice after a restart. One that an older version stored can still appear a second time.
- **A work item ends when its ticket is closed outside the factory** (artyomsv/code-spire#810)
  - An item that waits, is suspended or is stopped ends as **Completed** when its ticket is closed on GitHub, GitLab or Jira. Its open
    decisions leave the list and stay in the history. This also happens to old items, on one of the first scans after the update.
  - Nothing ends while a run works, a pull request of the item is open or was merged by hand, or the result of a push or a merge is not
    known. The app looks again on each scan.
  - A finished build of such an item that was not published is removed after `SPIRE_RUN_HELD_RETENTION` (7 days when not set; 0 keeps it).
  - An administrator can start the item again after the ticket was opened again. Opening the ticket alone starts nothing. A ticket that is
    closed again in that moment stops the start.
  - Jira uses the category of a status, so a renamed or translated status works too.

### Security

- **Failed messages are stored encrypted** (artyomsv/code-spire#809)
  - The messages in Settings → Dead-letter are encrypted in the database now. The first start of the new version also encrypts the old ones.
    A backup from before still holds them in plain text.
  - Stop the old orchestrator before the update. The upgrade notes in `docs/HISTORY.md` say how to check that nothing is left in plain text.
  - When two people replay the same message at the same time, the second one is refused after the first one succeeded. When a replay ends
    with an error, check first if the message arrived: a second replay can send it again.

## [0.9.3] - 2026-12-30

### Added

- **Claude Opus 5.6, Claude Sonnet 5.6 and Gemini Helium are in the model catalog**
  - The model catalog has three new models: Claude Opus 5.6, Claude Sonnet 5.6 and Gemini Helium. An
    install that reads the public catalog gets them at its next refresh, without an upgrade.
  - Claude Opus 5.6 needs an Anthropic organization with 30-day data retention, or one that is eligible
    to use it without. Otherwise Anthropic refuses the call.

### Changed

- **Newer Codex and Claude Code in the agent images**
  - The Codex agent images carry Codex 0.180.0 (was 0.177.4), for its bug fixes. The models it offers are the same.
  - The Claude Code agent image carries Claude Code 2.1.358 (was 2.1.345), which knows Claude Opus 5.6 and
    Claude Sonnet 5.6. On the older image a review on one of them without a chosen thinking level runs at
    `high`, not at the `medium` that the screen shows.
- **Every "you must act" message now has the same look**
  - The work items list, the work item page, the repositories page, the factory setup and the prompt
    editor show what waits for you in one kind of box: an amber border, a person icon and a bold title.
- **Approve a plan on the work item page, or in a dialog on the list**
  - The work item page shows Approve, Revise and Reject in its status box, beside the plan. No side panel opens
    for a decision. With another step open, the box has a button that shows the text to decide on.
  - The work items list has two buttons for a decision: one opens it in a dialog, the other opens the item page
    on the step that waits. A phone or a narrow window opens the item page.
  - A question that asks you to confirm keeps the keyboard inside until you answer it.
  - The plan shows one step at a time beside the list of all steps, also while you approve it.

### Fixed

- **A new review never uses a late answer of the old one** (artyomsv/code-spire#783)
  - When you ask for a new review of a commit while its old review still works, the new one never takes a late answer or a late post of
    the old review as its own. A post of the old review that was already on its way can still appear beside the new one.
- **A short outage of the tracker no longer stops a work item** (artyomsv/code-spire#825)
  - When the ticket could not be read at the moment of a delivery or of the start of a build, the item stopped, and a finished build was not
    pushed. Now the work waits, asks again each minute or when the rate limit ends, and goes on by itself. After 2 hours without an answer
    it stops as before. A restart of the server begins the 2 hours again. A work item that stopped before this update does not go on by itself.
- **A review that could not be posted is posted again, without paying for a new one** (artyomsv/code-spire#721)
  - When posting stops for good, the finished review is kept, encrypted. An administrator can select **Retry posting** on the failed
    review: it posts the kept review with the current account and costs no new review. **Re-run** still pays for a new one. A review that
    failed before this update was not kept, so it has no such button.
  - When GitHub refuses a review for its own limits, the review is not started again as a new paid one any more. Posting waits as long as
    GitHub asks and tries smaller parts. If that does not help either, it stops, and the kept review waits for **Retry posting**.
  - On GitHub a large review is posted in parts of up to 50 comments, the most severe findings first, with at least a minute between two
    parts. Only the first part carries the verdict, and the review is complete when the last part is posted.
  - When an answer of GitHub is lost, the next try first looks for what was already posted and does not post it a second time.
  - A retry that finds no readable kept review stops and says so.
  - The work item shows why the posting waits and when the next try is due. When the tries stopped, it says whether the review was kept.
  - A cancel also ends a posting that waits for its next try. A late failure or cancel of an older review can no longer stop the review
    that replaced it.
  - A repeated notice about an older commit no longer disturbs the posting of the current review.
  - The reviews list shows a pull request that is only watched, with its current commit.

### Internal

- Codex 0.180.0 reads feature switches from its vendor on a subscription seat. The run worker switches that call off.

## [0.9.2] - 2026-12-29

### Changed

- **The work items list loads faster, and the Approvals menu entry is gone**
  - The work items list reads only how each item stands now, not its whole history. Before, a list with long histories could take more than a second to load.
  - The Approvals entry left the menu. It only opened the work items list with the filter "Needs you", and that filter is still there. Old bookmarks open it.
  - The counts on the filter buttons stand on one line with their labels.
  - Old work items get the title of their ticket, a few every 5 minutes, while their source is on and the ticket can still be read. Before, the list showed only the number of an item that ended before titles were kept.
  - A work item still shows the profile it started with when its label is removed and no other label selects one.
  - For scripts: the rows of the work items API have no history, people, operators, land or pull request any more. Read these from the item itself.

### Fixed

- **Late steps of an old review no longer end or start a new one** (artyomsv/code-spire#783)
  - When you ask for a new review of the same commit, a late step, a late post or a planned retry of the old review no longer ends the new review, and it no longer starts the new review before its checks end.
  - Still wait for the end of a running review before you use **Continue** or **Re-run**. The new review can otherwise take over the old answer or the old post.
- **A page load after an upgrade shows the new dashboard**
  - The dashboard's server now tells the browser to ask for the page again before it shows its own copy.
    Before, a browser could show the old release until you reloaded the page. A browser that kept the page
    before this upgrade can need one last reload, and a tab that is already open still needs one after each upgrade.

## [0.9.1] - 2026-12-29

### Changed

- **The Deliver step shows the pull request with its title, its checks and the recorded pushes**
  - For a pull request on GitHub, the Deliver step of a work item shows the state, the title, the branches, the size and, while it is open, its checks. A bar shows them when all the counts are known.
  - Below it are the pushes that Spire recorded in this attempt, the newest first, with what each push was for and, when it is known, how it ended.
  - On GitHub, a completed work item shows the title, the branches, the size and the merge time of its merged pull request. After the upgrade each orchestrator reads the pull requests of completed items, at most 5 in a pass, with a pass every 2 minutes by default. A read that fails is tried again after 6 hours, or after a restart.
  - The page says when Spire read the pull request only when that was more than 10 minutes ago.
- **The work item page is easier to read at each step**
  - The page has no outer card. Each step has a title with a short summary beside it, and the status panel shows
    the total cost and, when they are known, the used repairs as numbers.
  - A Verify step that nothing checked shows an amber mark in place of a green tick. When it was skipped because no check
    commands are set, a button opens the build setup of the repository. Only an administrator can change it, and new commands
    apply to later work items.
  - For an administrator, a specification that the factory wrote starts with its outcome and its open questions, after any
    introduction. An acceptance criterion with several plain sentences shows the first one, and the rest opens on a
    click. A decision still opens on the full stored text.
  - Build shows a table for each group of runs, and Review shows the findings and the repair rounds as panels that open.

### Fixed

- **Continue gives a new review also after a restart** (artyomsv/code-spire#783)
  - When reviews start after the checks, **Continue** no longer reuses the finished review of the same commit if the orchestrator stops at that moment and GitHub reports the commit first.
  - Wait for the end of a review that still runs before you use **Continue** on the same commit. If the orchestrator stops at that moment, the result of the older review can still be taken for the new one.
- **Failed GitHub Actions jobs can run again before a work item asks a person** (artyomsv/code-spire#788)
  - When Review is `auto` and a review was skipped because GitHub Actions jobs of a factory pull request failed, the factory runs the failed jobs again if no failed check names a place in the code (a failed download, for example). It does so at most twice for each review attempt, and asks a person when they stay red. Automatic restart of skipped reviews must be on. A workflow run with a cancelled job or with more than 100 jobs is not run again.
  - GitHub runs all failed jobs of that workflow run again, and the jobs that depend on them.
  - The token of the factory account on GitHub needs the permission **Actions: Read and write** for this. Without it, the work item waits for a person as before and its page names the permission.
  - When the checks of a skipped review of a work item pass later, the factory tries to start the review itself. It needs a reviewer account that works, or a person is asked.
- **A large review is posted again, and a refused one can start again by itself** (artyomsv/code-spire#721)
  - On GitHub, one review now takes at most 50 inline comments, the most severe first. The other comments follow one by one for up to 4 minutes, and the text of the review lists what is left, as far as it fits. Before, GitHub refused a review with about 100 comments on every try.
  - When GitHub still refuses a review because of its limits, the automatic restart schedules a new review, not before the time that GitHub asks for. Automatic restart of failed reviews must be on, and its limits apply. When you save its settings, a restart that waits can come earlier. Each restart is a new review with its own cost.
  - After the update, a review that used up its tries on such a refusal in the last 7 days is scheduled to start again if it has no restart yet. It starts only when automatic restart is on and the pull request is still open at the same commit.
- **A conflict repair is told to give its database migrations numbers above the base's** (artyomsv/code-spire#732)
  - The factory now tells the agent that repairs a conflict to give each new database migration a number above the highest one of the base branch. Before, a lower number could be merged, and an application that uses Flyway could then fail to start.

## [0.9.0] - 2026-12-28

### Changed

- **Reviews shows open pull requests first and keeps your filters** (artyomsv/code-spire#786)
  - The Reviews page lists open and draft pull requests only. Tick "Show merged and closed" to see the others; the
    counts on the filter buttons follow it. Archived reviews are still shown by "Show archived" alone.
  - The back link of a review that you opened from the list returns to the list with its filters.
  - The "Closed" filter is now named "Stopped": it selects reviews that were cancelled, replaced, skipped or only observed.
  - The search boxes of Reviews and Work items have a button that clears them.
- **The resume dialog compares its options and fits a phone** (artyomsv/code-spire#785)
  - **Recheck and resume** now shows what each option keeps, removes and starts, side by side on a wide
    screen and as a short list on a phone. A blocked option always shows its reason, and the main button
    names the option that you selected. What each option of the dialog does has not changed.
- **Ineligible tickets now appear separately from All on the Work items page** (artyomsv/code-spire#642)
  - All shows and counts only tickets outside the Not eligible group, leaving more room on each page.
  - Choose Not eligible to inspect excluded tickets. Both counts stay visible when you switch filters.
  - `GET /api/work-items` without `status` now leaves out the tickets that are not eligible. Ask for `status=not_eligible` to get them.
- **The work item page shows one step at a time, and its texts read like documents**
  - The eight steps are a row across the top. Click one to open it. After a click, the address names the open step, so a copy of it opens the same one.
  - The reason, the cost and the workflow actions are in one box below the step row, whichever step is open.
  - An approval opens on the exact text that it approves. Choose Show formatted to read it with headings, lists and the address of each link.
  - For an administrator, a specification that the factory wrote is drawn with headings and lists. When it has an Outcome section, that section comes first, after any introduction. Choose Show source for the stored text.
  - For an administrator, a plan that the factory wrote is a list of steps with their goal, instructions and build result beside it. In a decision, every step is still shown in full.
  - A plan with several steps no longer says "one step", and builds with skipped checks are counted in one line.
- **The Deliver step shows the state of the pull request and what was pushed to it**
  - The Deliver step of a work item shows the last known state of its pull request on GitHub: a draft, ready for review, merged or closed. A merge or a close that the item recorded counts more than an older read. Before, it kept the draft state of the first delivery.
  - It also shows the branches and the size when they are known and, while the pull request is open, the checks and a conflict with its base. By default, Spire reads the pull requests of up to 20 items every 2 minutes, while they are delivered, reviewed or landed. The page says when it read this one.
  - Below it is a list of the pushes that Spire recorded in this attempt: the build, the repairs after a review and the land fixes, with the commit and, when it is known, how it ended. A /fix is not in it.
- **The work item page shows every run, finding and repair round in short tables**
  - The Build step lists each run that Spire started for the item, with what it was for, its status, start, time and cost. The runs are in groups: plan steps, repairs, specification and plan, and earlier attempts. Reviews and /fix runs are not in it. This replaces Run history.
  - Below the runs, a plan step with a recorded summary opens to what the agent decided and what it did not do as planned.
  - The Review step says first how many findings block approval and how many do not. A finding is one line and opens to its full text and, when it has one, a link to its comment.
  - The repair rounds are a table with the newest first. A round opens to its reason, its targets and what the fixer left.
  - After a readmit, the plan steps no longer show what the attempt before it built. Its runs stay in Earlier attempts.

### Fixed

- **A review repair can be kept for another push after an internal error of the forge** (artyomsv/code-spire#693)
  - When the forge refuses the push of a review repair, the work item and the repair round say so. Before, the round could look as if a person had stopped it.
  - When the forge reports an internal error of its rule check, the publisher tries the push up to two more times while its permit is valid. It reads the branch before each try. After a lost connection it only reads the branch and does not push again.
  - If the forge still reports this internal error and the branch did not move, the finished repair is kept, also when the run worker starts again. **Stop** releases it. A refusal because of access or a branch rule keeps no repair.
  - An administrator can choose **Push again** to deliver a kept repair without a new build. The review mode of the item must be `auto` and the build must still be stored. The factory checks the current permissions, the protected paths and the branch before it pushes.
  - **Recheck and resume** can start a new repair on the same commit after a refused push, a lost connection or a permit that no worker took, when it is confirmed that the branch did not move. This is a new build, and it counts as a repair. Earlier rounds and their charges stay visible.
  - When a changed policy or a lost build blocks the delivery of a repair, the item now says that the delivery failed. Before, it said that the repair was stopped. In both cases it waits for you.
  - New runs describe the errors of a clone, a checkpoint and a push in general words. The run page also hides the message of the forge in most older refused pushes. Other old details can still be shown.
- **A review repair can go on after a policy update or a lost answer** (artyomsv/code-spire#693)
  - When you save a policy while a finished repair waits for you, **Push again** and **Recheck** stay possible if the new policy allows them.
  - When the answer of the publisher of a repair is lost, the run worker reads the branch after the permit has ended. A repair that arrived goes on to its review. One that did not arrive can be checked again. If the host of the publisher is gone, the result can stay unknown. Then look at the branch yourself.

## [0.8.1] - 2026-12-27

### Fixed

- **A person's commit is merged only after a check succeeded on it** (artyomsv/code-spire#774)
  - After you continue an item on a commit that a person pushed, the factory merges it only when at least one check succeeded on that commit. Skipped and neutral checks do not count. In a repository without checks, merge such a commit by hand.
  - When the forge refuses to request the reviewer, the work item now says why, and the factory asks again every 10 minutes. The text also says what starts the review. Before, the item waited for ever. This also covers a reviewer name that GitHub does not know.
  - When the branch moved while a review waited for your approval, the review no longer starts on the old commit. The item asks you what to do.
  - `/approve` alone on the ticket no longer approves a merge after a person took the item over at land, or a merge of a commit that a person pushed. The reply gives the complete command.
  - An item with a generated plan that you take over while its build is checked can now go back to the plan or start over.
  - If a restart could not confirm that it closed the old pull request, open "Recheck and resume" again after a moment. Close the pull request by hand only when the dialog calls the close uncertain, and only after you checked its number, author, branches and commit. Keep its branch. If the dialog cannot verify the pull request, leave it alone.

## [0.8.0] - 2026-12-27

### Changed

- **Resume an interrupted work item without repeating its completed steps** (artyomsv/code-spire#657)
  - On a suspended item, an administrator opens **Recheck and resume** and chooses **Continue**, **Go back to the plan decision** or
    **Start over**. The dialog shows the pull request, the branch heads, the builds that are left, and why a choice is not available.
  - Continue during a build, before a pull request exists, repeats the interrupted step. It needs a base branch that has not moved, the
    starting point of the step, and enough builds for the rest of the plan.
  - Continue at review asks for a fresh review of the commit in the dialog and uses no build. Do not push before that review starts.
  - Continue of an interrupted review fix or land fix uses one repair and works on the same pull request.
  - Continue at land (GitHub only) asks for a new approval and uses no build. A new commit needs a fresh review first. A skipped check
    counts as passed there, so look at the checks before you approve.
  - The two restarts need a specification and a plan that the factory wrote. At review or land they close the old pull request once and
    keep its branch. When it is not sure that the close worked, look at that pull request, close it by hand if it is open, and
    confirm the same choice again.
  - An item that was suspended while its checks or its delivery ran cannot be resumed yet. Use **Stop work item**.
  - This was not tried live. The known open points are in artyomsv/code-spire#774.
  - Stop every old orchestrator before the update, and reload the dashboard after it. See docs/HISTORY.md, "Upgrading from v0.7.0".

### Fixed

- **A review no longer stays open when the message that its pull request closed was lost** (artyomsv/code-spire#777)
  - GitHub does not send a failed webhook again. When the "closed" one was lost, the review stayed open and its restarts failed on a branch that was gone. Now each GitHub repository is checked once per hour, and such a review becomes merged or closed. Its history says that the hourly check found it.
  - A review that waits for checks starts no run when its pull request is already merged or closed.
  - The bell no longer shows a review of a merged or closed pull request that failed or gave no usable result.
  - GitLab and Bitbucket are not checked yet. There is nothing to do at an update.
- **A run on Kubernetes starts on another node when its first node is full** (artyomsv/code-spire#763)
  - A run has a small proxy pod and a larger pod for the agent, and both must be on one node. When the first node had room for the small one only, the run waited about 11 minutes and failed. Now its pods are made again on another node after one minute without room, at most two times. After that they may go to every node again, and they wait there.
  - When no node has room, the run waits as long as before. The message then starts with "no node with room was found" and has the words of the scheduler.
  - There is no new setting, and the run worker needs no new right in the cluster.
- **Administrators can stop a stranded work item even after its label is removed**
  - Administrators can choose **Stop work item** on the detail page of any item except
    completed or stopped items. Enter a **Stop note** and confirm the displayed revision.
    This works for an invalid plan even when the tracker or forge is unavailable.
    It records the operator and note, withdraws the open decision and cancels the builds of the item.
    Their work that was not published is deleted later. Any open pull request stays open.
  - While a restart closes the old pull request, Stop is refused. Finish that restart first.
  - Stop withdraws queued work and takes effect even after a merge is sent. A push, pull
    request or merge already in flight may finish. The item stays stopped as results arrive.
  - Stopping a retired item preserves the deletion or transfer in history. Scans and
    operator commands cannot restart work on the original ticket.
  - An authorized Reject now stops work even after a profile save, label change or change
    to who may decide. It records the answer once and leaves no replacement verify decision.
  - Stop and Reject update **Needs you**, its count and pending decisions without a reload.
    Find the item under **Stopped** and check **Full history** for who ended the work.

## [0.7.0] - 2026-12-27

### Added

- **A stuck work item tries again by itself, once, when its cause changed** (artyomsv/code-spire#754)
  - On GitHub, a work item that waits after a failed repair can now start one new repair by itself when its pull request has a new conflict with the base branch. When the review of the commit passes later, or nothing blocks the merge any more after a failed repair at land, it asks for the land approval without a build.
  - At most one such repair starts for one commit, inside the limits of the item. What a person cancelled, stopped or rejected is never restarted, and a merge still needs your approval.
  - Recheck now repairs a conflict that appeared after a repair of failed checks. Before, it said that the conflict was already tried.
  - The page of the item says what it waits for, what was tried, and when a person must decide.
  - Retry land no longer asks for an approval when the pull request is closed or merged.
  - After the update, items that already wait may start a repair within minutes. Stop every old orchestrator first. See docs/HISTORY.md, "Upgrading from v0.6.1".
- **Several run workers can work side by side on Kubernetes** (artyomsv/code-spire#679)
  - `runWorker.replicas` (1 by default, 12 at most) sets how many run workers the chart starts. Each one has all the review and build slots. When one stops, the others go on. Two of them were tried on a local cluster with a stand-in agent, not with a model.
  - Raise `runWorker.runs.quota` in the same change: each run worker needs its own room. The chart refuses a quota that is too small, and deploy/README.md, "Several run workers", has the numbers.
  - Update in two steps: first this version with one run worker while nothing runs, then the replicas and the quota.
  - The chart now makes a `PodDisruptionBudget`, with one run worker too. A deploy user with limited rights needs rights on `poddisruptionbudgets`: docs/HISTORY.md, "Upgrading from v0.6.1".
  - The run workers go to different nodes when they can. A node drain takes a second ready one only when the replacement of the first is ready.
  - With more than one run worker the quota is the same with `runWorker.drainSeconds: 0`: a deploy leaves the pods of the builds and checks that it cuts for about 10 minutes.
  - A run worker that has finished its drain, or that stops, now gives back a delivery that it has not started, so another one can make it.
  - On Docker too, no delivery is made after `spire-drain` ended with 0. It is made after the next start.
  - When a run worker dies in the middle of a delivery, the item still stops with `publication_permit_expired`, also when the push landed. Look at the branch before you try again.
  - When a run worker dies in the middle of a build that an API key pays, the work item cannot go on, as before: its spending is not known. Make a new ticket. deploy/README.md, "Several run workers", has the details.
- **Run builds on a second Docker host** (artyomsv/code-spire#680)
  - A second machine with Docker can run its own run worker and share the work with the first one. deploy/README.md, "A second Docker host", has each step, and also the way back. This was tried with two Docker hosts on one PC, not with two machines, and not with WireGuard or systemd.
  - `deploy/compose.worker.yml` starts the run worker of the second host. `deploy/compose.shared.yml` opens the broker and the database of the first host to it, on one private address that you must name in `SPIRE_SHARED_ADDRESS`. A public address, `0.0.0.0` or another address than the one in `deploy/.env` is refused before a port opens. Make the firewall rules of the guide first: without them the containers of the runs reach the broker.
  - An installation with one host opens no new port.
  - If you already have two hosts, the order of the update counts: docs/HISTORY.md, "Upgrading from v0.6.1".
- **Work no longer waits for ever for the host of its build** (artyomsv/code-spire#680)
  - When the host that has a finished build takes no work and another host does, the item and the bell now say so.
  - After `SPIRE_FACTORY_HOST_WAIT` (60 minutes) the wait ends. A check ends as "could not run", a later plan step asks you (or fails when verify is off), and a
    retry starts from the base. A delivery waits without a limit until the host is back.
  - No permit goes to a host whose run worker stopped or was silent for 90 seconds. Before, such a delivery stopped its item.
  - After a host gets a new name, or its old one back, its run worker tells the orchestrator where the older builds are.
  - A build that only the build store has is delivered by any Docker host, also when the host that made it is gone.
  - The run page names the host on whose disk the build was kept when it finished.

### Changed

- **A run worker removes the disk of a build only on the host that made it** (artyomsv/code-spire#680)
  - A run worker on another host could record a finished build as removed while its disk was still there. Each build now has
    the name of its host, and only that host can say that the disk is gone. After that, any Docker host can close the build.
  - With Podman, or with a proxy in front of the Docker socket that refuses `/info`, set `SPIRE_RUN_HOST_ID` before you
    update. Without a name the run worker does not start.
  - On Docker, stop the old run worker before the new one starts. With several hosts the order of the update counts too: docs/HISTORY.md, "Upgrading from v0.6.1".
- **A check goes to a host that can read its build** (artyomsv/code-spire#680)
  - The check of a finished build, the next plan step and a retry now go to a run worker on a host that can read that build.
    When that host is full, only this work waits, and other work goes on. When it is away, the wait has a limit (`SPIRE_FACTORY_HOST_WAIT`).
  - When such work still reaches a run worker that cannot read the build, that worker starts nothing and gives it back. It is
    then sent again. Before, the build counted as lost. Update the orchestrator before the run workers.
  - With one host nothing changes.
  - When you change the name of a host, run the statements of deploy/README.md, "The name of the host", with the name that this host had before.
- **Each work item has 15 repairs of its own, separate from the builds of its plan** (artyomsv/code-spire#767)
  - A repair of a pull request, after a review or at land, no longer uses the builds of the plan. A long plan leaves the same number of repairs as a short one.
  - "Maximum runs per item" in a profile is now "Maximum builds of the plan", and it counts only these. So an item can start more builds than before. 0 still stops every build, and time, cost and calls still limit both together.
  - When an item has used its repairs, an admin can give more to this item only, with Raise limits.
  - The page of the item shows how many repairs are used and how many are allowed.
  - An item that is under way at the update keeps the builds it used and gets 15 repairs in addition. An item that already stopped at a limit does not go on by itself: choose Raise limits, or Recheck or Retry land where its page offers it.
  - Stop every old orchestrator before the update. See docs/HISTORY.md, "Upgrading from v0.6.1".
- **A new profile version can move the repositories that use the profile in the same step**
  - When you save a new version of a profile, the repositories that use the profile can move to it at once. Before, you changed each repository by hand.
  - Either every named repository moves or nothing changes. If the policy of a named repository changed since the list on screen was read, the save is refused, the panel stays open and the list is read again.
  - A move has the effect of a changed policy, as before: an open approval must be answered again, and a build that waits to start can be refused.
  - The Factory tab of a repository offers each profile at its newest version only. An older version that is already
    selected stays until you change it. To go back to an older version, create a new version from it on the Profiles page.
  - The Profiles page shows each profile once, with its older versions under it. This replaces the button that showed all
    superseded versions.
  - A policy change that is refused now says why.

### Fixed

- **The dashboard container no longer reads unhealthy while it works** (artyomsv/code-spire#680)
  - On a new Docker the dashboard container could read `unhealthy`, although it served the page. Its health check asked an IPv6 address, and the web server listens on IPv4 only. The check now asks the IPv4 address.
- **A new installation uses the ports of the guide** (artyomsv/code-spire#680)
  - `deploy/.env.example` set the ports of the dashboard and of the bundled Keycloak twice. The second pair, 34800 and 34867, is for the test stack and won. So a plain copy put Keycloak on another port than its address in the same file, and nobody could sign in. The second pair is now switched off. A `deploy/.env` that you have already does not change.
- **Each run worker removes the containers that it made for a build of another host** (artyomsv/code-spire#680)
  - A build in a build store can be checked and delivered on another Docker host than its own. What stayed there after a crash, sometimes with the access token of the repository, is now removed by a run worker of that host.
  - A check or a delivery of another host is no longer recorded as removed or ended by a host that cannot see it. On Docker, when a host gives no sign of life for two hours, its open delivery is ended: with "may have pushed" when its publisher was started, and else with "nothing was pushed".
  - When the name of a host changes, the log now has seven statements for each name that it may have had. Run only those with a name that this host really had. Until you run them, its older builds stay on its disk.
- **A short fault of the runtime or the database no longer stops a finished build before its delivery** (artyomsv/code-spire#679)
  - When a finished build is ready for delivery, the run worker now tries again for as long as it is allowed to deliver, for 5 minutes at most.
    When too little of that time is left, the delivery starts again about a minute later.
    Before, one failed question to the cluster, to Docker or to the database stopped the work item, and the build was lost.
  - A run worker that was drained by hand and still runs now gives another run worker more time to take a delivery.
    Before, it could put the same delivery off again and again when the other one was slow.

## [0.6.1] - 2026-12-26

### Added

- **Raise the limits of a work item that stopped at one** (artyomsv/code-spire#755)
  - When a work item stopped at a limit of its profile and no decision is open, an admin can choose **Raise limits** on its page and enter a note. The item takes the current limits of its profile and the ceiling, or gets more builds for itself only, or both. It then goes on from the same phase. At review the pull request is read again, and at land you approve again.
  - The branch, the pull request and the finished plan steps stay. Modes, gates and protected paths do not change. Earlier, a higher limit in the profile did not help an item that was already admitted.
  - More builds for one item may go over the profile and the ceiling. The history of the item shows who raised the limits, the note, and the old and the new numbers.
  - A finished build of an item that stopped because a limit was used up now waits for the approval lifetime of the profile. Only then does the time begin after which its disk is freed (7 days by default). Before, that time began at the stop.
  - Update every orchestrator before you raise limits for the first time: an older one loses the extra builds. See docs/HISTORY.md, "Upgrading from v0.6.0".

### Changed

- **A deploy on Kubernetes lets running builds and reviews finish** (artyomsv/code-spire#678)
  - When a deploy replaces the run worker, the old one finishes the builds, checks, fixes and reviews that it has, for up to 100 minutes (`runWorker.drainSeconds`, 6000 seconds). The new one takes new work meanwhile.
    `helm upgrade --reuse-values` gives no drain: set `runWorker.drainSeconds` and the quota yourself.
  - If you changed the strategy of the run worker's Deployment to `Recreate`, remove that change or set `runWorker.drainSeconds: 0`. Else no run worker takes work while the old one finishes.
  - The quota of the run namespace counts every slot twice, because both run workers are at work together. The default is now 27 pods, 32 CPUs and 35Gi at the limits. If you set `runWorker.runs.quota` yourself, raise it, or set
    `runWorker.drainSeconds: 0` to keep the old behaviour. The chart refuses a quota that is too small and names the key, when it is written in a form such as `27`, `500m` or `35Gi`.
  - If you raised a time limit of the run worker, or `SPIRE_RUN_RESULT_ACK_SECONDS` above 57, raise `runWorker.drainSeconds` too. The run worker refuses to start when it is shorter than its longest run.
  - The run worker now also refuses to start when the record age of a lane is shorter than the longest run of that lane, on Docker too. The defaults pass. If you raised a time limit or
    `SPIRE_RUN_RESULT_ACK_SECONDS`, raise the variable that its log names to the number that it names.
  - The run worker now gets 90 seconds to stop, not 60, on Docker and on Kubernetes. If you use a Compose file of your own, set `stop_grace_period: 90s` for it. If you raised
    `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT`, it must now be below 405 seconds at the other defaults, or the run worker refuses to start.
  - If you lowered `SPIRE_RUN_ORPHAN_STALE_AFTER_SECONDS` to 495 or less, raise it to 496 or more, or lower `SPIRE_RUN_HEARTBEAT_LIVENESS_LIMIT`. The run worker refuses to start
    with it at the other defaults. The least was 466.
  - The update to this version does not do it yet, because the pod that it replaces was made by the older chart. Update when nothing runs, and read docs/HISTORY.md, "Upgrading from v0.6.0", first.
- **Builds go to a run worker that has a free slot** (artyomsv/code-spire#679)
  - Each run worker now reports the runs that it has. New builds, checks, specifications and plans go to a worker with room. For this the topic of the runs needs at least one partition for each run worker.
  - When a deploy on Kubernetes lets the old run worker finish, the new one takes work meanwhile. The runs that the old one still works on use no slot of the new one. This starts with the deploy after this update.
  - A `/fix` and a run that you start by hand still do not wait. They go to the least loaded worker.
  - On Kubernetes the run worker gives the topics `cs.run-commands` and `cs.review-runs` at least 12 partitions. With a broker of your own it needs the right to do that, or it logs the commands for you to run.
  - On Docker the topics stay as they are, unless you set `SPIRE_RUN_TOPIC_PARTITIONS`. With several run workers set it to at least their number, or only one gets builds. Several run workers that build must share one Docker daemon or one run namespace.
  - `SPIRE_FACTORY_SLOT_HOLD_LIMIT` no longer ends the slot of a run that a working run worker reports. A run that its worker does not report any more gives its slot back after 2 minutes at most. For a run of a worker that stopped or went silent, the limit still counts.
  - Update the orchestrator before the run worker. Going back to 0.5.0 or older needs a step first when the topic has more than one partition, as it has on Kubernetes. See docs/HISTORY.md, "Upgrading from v0.6.0".

## [0.6.0] - 2026-12-25

### Added

- **A run worker on Docker uses your S3 bucket too** (artyomsv/code-spire#675)
  - With S3 selected, a run worker on Docker sends each finished build to the bucket. When the bucket is known to have the whole build, its containers, volumes and networks are removed from the
    host, and checks, later steps, retries and deliveries read the bucket. Until then the build stays on its disk. A build that starts with Disk selected is not put in a bucket.
  - The bucket must be reachable from a container on Docker's default network, and not only from the host. An `http://` bucket must be reachable without the company proxy.
  - With Disk selected too: when the run worker stops during a delivery and the container that pushes is gone after that, nothing is pushed a second time. The delivery ends and says that nobody knows
    whether it pushed.
  - An approved delivery of a build in a bucket now has at least 5 minutes, because the build is downloaded first. The download may take about 4 minutes on Docker. A build that needs
    longer waits: deploy/README.md, "Build storage", says what to do.
  - Use one Docker host for each database.
  - Upgrading, also with Disk selected: first let builds, checks and open deliveries end, and stop the old run worker. Then update the orchestrator before the run worker, and the publisher image with the run worker. If you set the record ages of the run worker yourself, read
    docs/HISTORY.md, "Upgrading from v0.5.0". Going back to an older version needs steps too; they are there as well.
- **Finished builds can be kept in your S3 bucket** (artyomsv/code-spire#682)
  - With S3 selected in Settings → General → Build storage, the run worker sends each finished build to the
    bucket. It is encrypted with a key of its own.
  - An upload that fails, takes too long or is cut off does not fail the build. When the Kubernetes pod that checks and sends the build is lost, the build is checked
    once more without an upload. The run page then says why the build is only on a disk. The time of a finished build's upload does not count against the
    ticket's time limit.
  - The active time of a build on Kubernetes no longer includes the check of its result after the agent has ended.
  - On Kubernetes, set the new chart value `runWorker.runs.egress.store` when the pods of a build cannot reach the store yet. Without it they reach public addresses and your `extraCidrs`, on ports 443 and 80. The Test button
    does not test this: it runs in the orchestrator and not where the builds run.
  - On Kubernetes the run worker now refuses to start when an address block in `runWorker.runs.egress.extraCidrs`, `agentCidrs` or
    `deniedCidrs` is not a plain `address/prefix`, for example with a leading zero. Check these values before the update.
  - On Kubernetes the build lane needs a longer record age: 5700000 ms at the default times, and more if you raised a time limit. The new default is 6300000.
    If you set the age or raised a time limit yourself, check the sum in deploy/README.md, "Slow storage", or the run worker may refuse to start.
  - If S3 is already selected, it is used from the first build after the update. Select Disk first if you do not want that.
  - Upgrading: follow docs/HISTORY.md, "Upgrading from v0.5.0". The publisher image goes with the run worker.
- **The run page says where a build is kept, and earlier S3 places can be deleted** (artyomsv/code-spire#674)
  - The run page says where a build was kept when it finished. If S3 is selected and the build is on a disk, it says why.
  - Settings → General → Build storage lists the S3 places that you used before, with the number of builds that still need each one
    and the date of its newest build. An admin can delete a place that no open work item needs.
  - Upgrading: follow docs/HISTORY.md, "Upgrading from v0.5.0". Let the factory work end, stop the old run worker and the old review worker,
    then update the orchestrator before the run worker. A broker that does not make topics by itself needs the new topic `cs.build-stores`.
    A broker with access rules must let the orchestrator write to it, and each run worker read it with consumer groups that begin with `spire-run-worker-build-stores-`.
- **A work item opens its pull request and lists the findings of its newest review** (artyomsv/code-spire#624)
  - "Open pull request" stands beside the ticket link and in the Deliver step, from the first delivery on, also while a later
    build of the same attempt runs.
  - The Review step shows the verdict and the round of the newest review, and each finding in one line: what blocks approval first, then
    the other open findings. Closed findings (fixed or declined, for example) and findings that were not posted are in two separate lists. A re-review changes the list
    without a reload.
  - On GitHub and Bitbucket Cloud, a finding that has an inline comment links to it. On GitLab the findings have no link of their own yet; the
    pull request link and the review page still work.
- **A build can run in an agent image with a JDK, so Java is compiled and tested** (artyomsv/code-spire#634)
  - The new image `spire-agent-codex-java25` is the Codex agent with JDK 25. Gradle and Maven come from the repository's own wrapper.
  - Repositories → Factory → How it builds has a new choice, Agent image. The agent and the check commands of every build of a ticket that is
    prepared after that run in that image, and so does a `/fix`. The approval of a plan shows it and covers it. With no choice nothing changes.
  - The deployment lists the names: `SPIRE_FACTORY_TOOLCHAIN_IMAGES` on Docker (none by default), `factory.toolchainImages` in the chart
    (the Java image by default when the chart deploys the run worker).
  - The memory and the CPUs of an agent and of a check command can be set: `SPIRE_RUN_AGENT_MEMORY_MIB` and `SPIRE_RUN_AGENT_CPU_MILLIS`, or
    `runWorker.runs.limits` in the chart. The chart refuses a quota that is too small for them.
  - An agent that goes through the run's own proxy now also gives it to programs on a JVM, so `./gradlew` can download what the repository's list
    of hosts allows.
  - The hosts to open, the memory a Java build needs and the cost are in deploy/README.md, "Builds that compile Java".
  - Upgrading on Kubernetes: if your cluster uses a registry of its own, copy the new image there or set `factory.toolchainImages.codex.java25` to `null`.
    Choose no agent image until the orchestrator is updated. Before you go back to an older one, let the tickets prepared with an agent image end.
    See docs/HISTORY.md, "Upgrading from v0.5.0".
- **A run worker can finish its builds before you update it** (artyomsv/code-spire#678)
  - Run `spire-drain 4260` in the run worker's container before an update. The worker then takes no new work except approved deliveries, and finishes what it has.
    Approve no delivery while you drain.
    Update only when the command ends with exit code 0: it also ends when its time is over. If a delivery starts after that, run the command again. New work waits for the next worker. The exact command and the exit codes are in deploy/README.md, "Several builds at a time".
  - A drain cannot be taken back: the worker takes nothing until it is restarted or updated. A check that was sent just as the drain began can be reported as
    "could not run"; answer its gate then.
  - The cancel of a build, a `/fix` or a run that you started by hand is now stored and sent again, for one day at most, until the run ends. Its reason can
    have 2,000 characters at most.
  - A `/fix` that did not start for 30 minutes is cancelled when an automatic fix takes its place. A `/fix` that you cancel counts for its two limits, unless
    the run worker says that it never began.
  - This is for Docker. On Kubernetes, update the run worker when no build, `/fix`, check, delivery or review runs. The update to this version cannot use it yet, because the older run worker does not have the command.
- **The disk of a build is freed when your S3 bucket has the build** (artyomsv/code-spire#683)
  - With S3 selected, the disk of a finished build is deleted when the bucket is known to have the whole build. Checks, later steps, retries and
    deliveries then read the bucket. A build whose upload failed stays on its disk, as before.
  - With an `http://` bucket the disk is deleted later, 45 minutes or more after the build was stored. The app first waits until the upload link has ended,
    and then checks that all of the build can be read. The bucket must also have an IPv4 address (a name that leads to one is fine), or the disk stays. Leave room in the quota for these disks, or use `https://`.
  - The bucket then has the only copy. Do not delete it or its objects while builds wait, and set no rule that deletes objects by age.
  - When the bucket does not answer, a delivery waits until it does and the Deliver step says so, a check says that it could not run, and the next plan step
    waits. Retry build says that the bucket does not answer, and the decision stays open so that you can press it again later.
    An `/approve` comment that would retry the build is not taken either, and a reply says so; write it again later.
    A build that was sent just before the bucket stopped answering can still fail.
  - Upgrading on Kubernetes: stop the old run worker and wait until its pod is gone, before you update. Going back to an older version needs
    steps too. Both are in docs/HISTORY.md, "Upgrading from v0.5.0".
- **Search the Work items list by ticket number, title or label** (artyomsv/code-spire#644)
  - A search field on the Work items list looks through the whole list, not only the page on screen, and works together with the status and the
    repository filter. The words are in the page address, so Back and a shared link keep them.
  - The numbers on the filters do not change with the search, as on Reviews.
  - Every label of a ticket is found, also one that no policy uses. After the update an existing item is found by its title and its labels when the first
    full scan of its source has seen the ticket. A GitHub scan lists open tickets only, so the item of a closed ticket can be found by its number only, until the
    factory reads that ticket directly, it is opened again or, with the issue webhook on, a label is added or removed.
  - The names of the labels are now kept with the work item, encrypted, like the title. What is hidden, for example because the tracker refuses access, is
    not found by its words.
  - A ticket number is found with or without its `#`.
  - Four searches run at the same time. When more people search a long list at once, a search can answer that the server is busy, with a button to try again.

### Changed

- **/fix is switched on per repository and can be paid with a subscription seat** (artyomsv/code-spire#625)
  - Settings → Repositories → Factory has a new step that turns `/fix` on or off for the repository. A fix uses the repository's build
    setup: harness, model, thinking level and payment. On a subscription seat it follows the rules of a build: when every seat rests, the fix
    is refused with the time, and no API key is used in its place.
  - With `/fix` on and something missing, for example the build setup or an account, the step and the bell say what it is. When a `/fix` is refused, the review's timeline
    in the dashboard says why; the pull request gets no reply.
  - `SPIRE_FACTORY_FIX_HARNESS` and `SPIRE_FACTORY_FIX_MODEL` no longer configure `/fix`. When both are set, the first start after the
    update switches `/fix` on for every repository that exists. The next release does not read them, so remove both when you are
    sure that you stay on this version: each start logs a warning while one of them is set. Do not skip this version when `/fix` was on.
  - Upgrading: a repository with no build setup refuses `/fix` until you make one, and one with a build setup now uses its model and payment.
    See docs/HISTORY.md, "Upgrading from v0.5.0".
  - A work item that stopped because a person acted on it now says so in words.
- **A failed run says what went wrong in plain words, with the vendor's message** (artyomsv/code-spire#626)
  - The Failure section of a run page now has a readable title with the code as a small label, the vendor's error in its own
    words, without the secrets that the app recognises. A complete https address in it is a link when it passes a safety check. The session and request ids can be copied for a support ticket.
  - One line says whether anything was pushed and what was charged, or that it is not known.
  - When the error code shows that the credential or the vendor's account is the cause, the section links to Settings → AI providers.
  - The review page shows the same section when its review ran on a harness and that run failed. Failure texts of such
    reviews and replies use the same titles.
  - Runs that failed before the update keep their old text under the new title.
  - Upgrading: update the orchestrator before the dashboard, and the run worker together with its publisher image. See docs/HISTORY.md, "Upgrading from v0.5.0".
- **Answer a decision on the ticket with /approve or /reject; comments no longer pause work** (artyomsv/code-spire#621, artyomsv/code-spire#614)
  - `/approve` or `/reject` alone answers the only open decision of a ticket, when an allowed person writes it more than 30 seconds after the decision
    opened. A decision about protected files is answered in the dashboard only.
  - The factory's comment with a specification, a plan or a preparation ends with the complete commands to copy, when it opens a decision.
  - When an allowed person writes a command that cannot be used, on a ticket that the factory works on, it gets one reply with the reason and, while a decision that a comment can answer is open, the right command. A command in a restricted comment gets no reply, because everyone who reads the ticket would read it; neither does one that is restricted or deleted on Jira or GitLab before the reply is posted. A command on a pull request gets one only when the ticket is in the same GitHub repository.
  - No comment on a ticket pauses factory work now, and none changes a ticket that the factory never started. A push to the branch or an ordinary comment by a person on the pull request still does.
  - A specification, a plan, a reply or the comment and ticket close after a merge that a tracker outage or a slow tracker stopped before anything was sent is now tried again, on GitHub and GitLab tickets; on Jira this holds for the comments.
  - `/review`, `/finding`, `/approve` and `/reject` on the pull request, from a person with push access, no longer pause work. Neither does `/fix` from a person who may use it.
  - Upgrading: use the short commands only when the gateway and the orchestrator are both updated. With the older orchestrator, a person's ticket comment can still pause the item and close its decision. Only the complete command from an allowed person answers it.
  - To stop work from now on, use the dashboard or comment on the pull request. Before you go back to an older version, read docs/HISTORY.md, "Upgrading from v0.5.0".

### Fixed

- **The factory's ticket scan no longer uses up the GitHub request limit** (artyomsv/code-spire#638)
  - The scan reads a ticket only when it has a factory label or a work item, or when the tracker's list does not state its labels. It asks the
    tracker only for tickets that changed since the last scan, and reads the whole list every six hours, after a Refresh by an admin,
    and after a change of the policy, the account or the allowed people. This is the same for GitHub, GitLab and Jira.
  - An item that waited because the tracker did not answer goes on by itself after the next good read of its ticket.
  - A ticket without a factory label gets no work item any more. The items that such tickets already have leave the Work items list at the first
    scan of their source after the update, unless anything ever happened to them. Nothing is deleted, and a factory label brings an item back.
  - The scan of one source sends about 100 requests in five minutes at most. On GitHub it also stops while the account has few requests left, so reviews and
    builds keep theirs. It goes on at the ticket where it stopped. A few of these requests are kept for the check that hides a ticket's title when the bot may no longer read the ticket.
  - When the tracker refuses a read because of its rate limit, the preparation of a ticket waits for the reset and does not count it as a failed
    try. The item stays under **Running** and says what it waits for. It waits like this six times in a row at most; a refusal after that counts as a failure.
    An item whose specification or plan run was already queued then stops, and you must re-admit it.
  - Upgrading: V179 runs at the start of the orchestrator. Do not run an older orchestrator beside the new one. Going back to an older version
    needs one SQL command: docs/HISTORY.md, "Upgrading from v0.5.0".
- **Two run workers no longer end each other's checks** (artyomsv/code-spire#677)
  - Each run worker that takes builds ended every check that it did not run itself, and its clean-up could stop a build that another run worker was checking or delivering.
    A check now names its run worker, and only that one, or one that finds it dead, ends the check.
  - A second run worker still adds no speed, and two of them were not tried in a live installation.
  - With one run worker too, the clean-up no longer stops a check or a delivery that begins at the same moment.
  - When a run worker crashes, its check can be recovered ten minutes (the default) after its last sign of life, no longer after 5 seconds. The next free recovery pass
    then removes its resources and reports "could not run". The check keeps its build slot until then. After a normal stop it takes seconds.
  - Before the update, let running builds and checks end, then stop the old run worker. Builds that wait for a decision may stay. The upgrade notes have the steps.
- **A delivery on Docker reports its end also when its build was pruned** (artyomsv/code-spire#677)
  - When every container and network of a build was removed during its delivery, nobody reported the end. It is now reported as unknown, and nothing is
    published a second time. A delivery that had not started is ended too, so what is left of its build can be removed later.
- **GitHub bot reviews and comments no longer pause factory work** (artyomsv/code-spire#656)
  - If a bot push moves the pull request to a different commit during review, the factory hands the item to the operator. Human takeover still requires an operator to resume work. Before you go back to an older version, stop items that were handed over this way.
  - Bots are the accounts that GitHub marks as bots, such as apps, and the repository's own reviewer and factory accounts. Any other ordinary account counts as a person, also when a script uses it.
  - External comments stay out of factory fix targets.
  - For GitHub, the dashboard shows who paused work and what they did beside **Recheck and resume**. Older pauses, and those on GitLab and Bitbucket, show the account id. Later comments and pushes leave the original cause visible.
- **The limit of threads for Docker agents and checks can be raised, so a Java build fits** (artyomsv/code-spire#634)
  - `SPIRE_RUN_AGENT_MAX_TASKS` sets how many processes and threads an agent and a check command may have on Docker. It stays 512 when you do not
    set it. Set it to 4096 for Java builds: Gradle with the tests of this repository needed 555 and failed with "unable to create native thread".
  - The clone, prepare and publisher containers keep 512, and the proxies keep 64. On Kubernetes the cluster sets the limit.
- **Land names the rule that blocks a merge, and resolves the threads you approve** (artyomsv/code-spire#655)
  - An approved land could stop because GitHub blocked the merge, and the dashboard did not say why. The Land step
    now names the rule: open review threads with links, requested changes, a missing approval, a code owner who may
    still have to approve or a required check. A rule that could not be read is named too, and an unknown cause is called unknown.
    An item that stopped before the update can name the rule only after you retry and approve the land again.
  - The land decision now lists the reviewer's open threads whose findings do not block approval. After you approve in the dashboard, the bot replies on
    these threads with the reason and resolves them before the merge. A thread that a person opened, where a person spoke last, whose finding blocks by
    then, or that could not be answered within 10 minutes stays open. The findings stay open in the review.
  - A land decision that was already open before the update lists no threads, and approving it resolves none. An
    approval from the ticket or from a pull request review resolves none either, because only the dashboard shows the list.
    If GitHub then blocks the merge on open threads, resolve on GitHub the ones that the bot may not close. Then press **Retry land** and approve the new decision in the dashboard.
- **Needs you no longer counts work items that the factory is preparing by itself** (artyomsv/code-spire#613)
  - A ticket the factory is about to copy or write a specification or plan for is shown as **Preparing** under **Running**. If the
    factory cannot start that step, for example because the build setup is missing, the item returns to **Needs you** with the reason. An
    item that the factory stops later is still under **Stopped**.
  - The **Needs you** banner shows the ticket, its repository and its title apart from the button for the next action, so a title no
    longer reads as a message of the dashboard. It names up to three items of the page on screen,
    also ones that it only counted before, with a **View item** button.
  - In `GET /api/work-items`, these items are filtered and counted as `preparing` and no longer as `awaiting_input`.
- **An open finding is no longer left out of the count when a closed one has no comment** (artyomsv/code-spire#624)
  - When a re-review judged a finding that has no inline comment, every finding carried over from earlier rounds was left out of
    the open count. A blocker that was still open could then be missing from the verdict, the land check and the reviews list.
- **A Re-run gets every try, and a review whose post was not confirmed is looked for** (artyomsv/code-spire#727)
  - After a review had used all its automatic tries, a Re-run on the same commit got only one. It now starts with the full number. The costs of the two runs stay separate.
  - When GitHub saves a review but its answer is lost, the reviewer now looks for the review up to three times before it reports a failure, also on the last try. The waits between take about 15 seconds together. A review that is found is kept, and no second one is posted. A review that GitHub shows only after the last look is still reported as failed when no try is left.
  - On GitHub, the post of a review may now take 60 seconds instead of 10.
  - The review worker now refuses to start when `SPIRE_KAFKA_ACK_MAX_AGE_MS` is 780000 or less, also when you made the time limit of a model call short. The default, 1800000, is fine.
  - Upgrading: stop the old review worker before the new one starts. The old one can report a wrong comment thread when it takes over a half-finished post.
- **The Work items list keeps ticket titles, so most rows show more than a number** (artyomsv/code-spire#643)
  - The title is now kept with the work item, encrypted. The list no longer asks GitHub, GitLab or Jira for each row, so it is there at
    once and does not use up the request limit.
  - A renamed ticket normally shows its new title after the next successful scan of its source, about every 5 minutes. An item that is
    busy at that moment gets it at a later scan. Its own page also shows the title that the ticket has now, when the two differ.
  - After the update an existing item shows its number until the next scan. A GitHub scan lists open tickets only, so the
    item of a closed ticket can keep the number in the list until the factory reads that ticket directly, it is opened again or, with the issue webhook on, a label is added or removed; its own page
    still shows the title. The items of a source that is switched off show the number until it is switched on
    and scanned.
  - When a source gets another account, or its account a new token, its items show their number until the ticket has been read again.
  - When the tracker refuses the account a ticket or its whole repository, or GitHub Issues are switched off there, those titles are
    hidden until it can be read again. They are also hidden while the source, its repository or its account is switched off.
    A ticket that only disappears from the tracker's list, for example a GitLab issue made confidential, is noticed when its turn comes: each scan
    checks three such tickets, so with many closed GitHub tickets it can take hours.
  - The scan stores no ticket text or comments. A specification copied from a ticket is stored encrypted, as before.
- **Work items show subscription prices in blue alongside real API spend** (artyomsv/code-spire#646)
  - The list and detail show what the subscription calls of an item's own runs would have cost at API prices.
    Reviews of its pull request are not included.
    Only real spend counts toward budgets and limits.
  - Hover over an asterisk or dash to see why a price is partial or unavailable.
  - Open Run history on a work item to see each run’s price and follow its link, including
    specification, plan and build runs from earlier attempts.
- **Automatic repairs can find Java test failures deeper in long CI logs** (artyomsv/code-spire#718)
  - Repairs now search the last 4096 KiB of each failed job’s log by default, up from 256 KiB.
  - Saved limits still apply. Clear the CI log limit in Settings → General to use the new default.
  - On GitHub, the reviewer needs read access to Checks and Actions to verify related failed jobs in the same run.
  - A required GitHub Actions check that reports only an exit code can now start a repair using test failures or source
    locations from other failed jobs in the same run. Those jobs add evidence without adding blockers.
    From those jobs, a fact is used only when its file, or a source file with the name of its test class, is in the repository.
  - When waiting for all GitHub checks, repairs skip a duplicate summary only when every failed
    dependency already has a repair target with diagnostics. The reviewer needs Contents read access
    to verify the workflow. The summary still counts toward the gate.
  - If a fixer leaves a check unresolved and the build was held before delivery, Recheck and resume
    can retry the same commit with fresh diagnostics. The previous run still counts toward item limits.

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
