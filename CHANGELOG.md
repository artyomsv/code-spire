# Changelog

What changed in each release, newest first. The release writes this file from the fragments in
`changelog.d/` (see `changelog.d/README.md`); do not edit it by hand. Releases up to v0.2.17 are
not recorded here: their notes are on each GitHub Release.

<!-- changelog:releases -->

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
