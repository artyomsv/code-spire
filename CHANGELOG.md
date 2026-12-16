# Changelog

What changed in each release, newest first. The release writes this file from the fragments in
`changelog.d/` (see `changelog.d/README.md`); do not edit it by hand. Releases up to v0.2.17 are
not recorded here: their notes are on each GitHub Release.

<!-- changelog:releases -->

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
