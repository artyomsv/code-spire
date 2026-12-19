# Changelog

What changed in each release, newest first. The release writes this file from the fragments in
`changelog.d/` (see `changelog.d/README.md`); do not edit it by hand. Releases up to v0.2.17 are
not recorded here: their notes are on each GitHub Release.

<!-- changelog:releases -->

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
