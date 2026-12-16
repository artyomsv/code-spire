# Changelog fragments, a "What's new" dialog and a changelog page: design

Date: 2026-12-16. Size: a medium change (one tool, two workflows, one migration, three UI pieces).
Status: design, not built. Nothing here is verified by a run.

## Intent

An operator who upgrades a deployment learns what changed only by reading GitHub. The repository has
no `CHANGELOG.md`, no fragment directory and no place in the dashboard that names a release
(`docs/HISTORY.md` is a delivery log for builders, and release.yml publishes GitHub's generated notes).
The two sibling repositories already solve this with one small file per change, collected at release.
This design brings that here and shows the result in the dashboard.

## Goals

- Every pull request that changes shipped code adds one changelog fragment; CI refuses one that does not.
- A release turns the pending fragments into a section of `CHANGELOG.md` and into data the dashboard reads.
- After an upgrade, each operator sees once what changed since the version they last saw.
- A page, opened by an icon in the top bar, lists every recorded release.

## Non-goals

- No automatic version bump and no automatic tag. A person still pushes the `v*` tag.
- No backfill of releases before this feature (v0.2.17 and earlier). See open question 2.
- No per-module changelogs. This repository releases every image at one version.
- No notice of a newer version that is not deployed yet (no update check).

## Anti-goals

- A fresh operator must never get the whole history in a dialog.
- A release must never ship a version with no recorded section. (A fragment merged while the release pull
  request was open ships in that tag and is announced with the next release; refusing it would leave the
  version uncuttable. Amended 2026-12-16 after review.)
- The gate and the release must never disagree on what a valid fragment is.
- No new user-visible occurrence of the working product name.

## What the two references do

### quil (`E:\Projects\Stukans\quil`): one product, fragments and an in-app dialog

| What | Where |
|---|---|
| Fragment rules: `changelog.d/<type>-<slug>.md`, types `added changed deprecated removed fixed security internal none`, a three-line `headline:` front matter (at most 64 bytes) on the six user-facing types, body is the bullet text | `changelog.d/README.md`, `.codespire.d/release-and-changelog.md` |
| One script owns the grammar: `--filter-names`, `--validate`, `--check`, `<version> <date>` (promote) | `scripts/promote-changelog.sh`, tested by `scripts/test-promote-changelog.sh` |
| PR gate: validate, then require a NEW fragment when a file outside a denylist changed. No opt-out label; the opt-out is a `none-<slug>.md` file | `.github/workflows/ci.yml`, job `changelog` |
| Release on every push to master: bump from commit subjects, `--check`, promote into `CHANGELOG.md` and `internal/changelog/highlights.txt`, delete fragments with `git add -A -- changelog.d`, commit with a PAT, tag | `.github/workflows/release.yml` |
| Data the binary embeds: a line file, `V <version> <date>` then one letter and a headline per entry. Nothing is backfilled | `internal/changelog/highlights.txt`, `internal/changelog/changelog.go` (`All`, `Latest`, `Between`) |
| The dialog: compare a stored last-run version with the running one, write the new marker, show the window in between. No marker means a fresh install and shows nothing. Deprecated and Removed fold into Changed | `internal/tui/whatsnew.go` (`resolveWhatsNew`, `splitEntries`) |
| A web panel that shows only the newest release and is never opened automatically | `web/src/components/WhatsNewPanel.svelte` |

### monorepo (`E:\Projects\Stukans\monorepo`): many units, a ledger, no UI

| What | Where |
|---|---|
| Fragment per unit: `<unit>/changelog.d/<type>-<slug>.md`, front matter `headline` (at most 100 bytes), `audience: customer\|internal`, `category`, `apps`, `refs`, `breaking`; `key: value` lines, an unknown key is an error | `docs/engineering/changelog.md` |
| One Node tool owns every rule: `validate`, `check-registry`, `gate`, `promote`, `pending`, `app-notes`; tested with `node --test` | `tools/changelog/changelog.mjs`, `tools/changelog/test/changelog.test.mjs`, `tools/changelog/registry.json` |
| PR gate with no `paths:` filter, so a required check never stays pending | `.github/workflows/pull-request-changelog.yml` |
| Promote at a unit's publish: writes `changelog.md` and one JSON line per fragment in `changelog.jsonl`, takes only fragments present in the built commit, deletes them, pushes | `.github/actions/process-changelog/action.yml` |
| App release notes after a production deploy, from the ledger | `.github/workflows/app-release-notes.yml`, `docs/release-notes/<app>.md` |

No application in the monorepo shows these notes in its UI: a search of its `.tsx` sources for the
ledger, the release notes and a "what's new" screen found nothing.

### The `/changelog` skill (`E:\Projects\Stukans\dotai\claude\commands\changelog.md`)

It predates fragments: it writes `{VERSION}`/`{DATE}` entries into `changelog.new` or `CHANGELOG.md`,
with a bare ticket number and an author line. The monorepo's gate now refuses `changelog.new`. It does
not define the fragment format and is not used here.

## Adopt, adapt, drop

| | Decision | Why |
|---|---|---|
| Adopt | quil's layout: one `changelog.d/` at the root, quil's eight types, `headline:` front matter, `none-<slug>.md` as the opt-out | One product at one version, as in quil |
| Adopt | The monorepo's tool shape: one Node file with `node --test` tests | ci.yml's `dashboard` job already has Node 26 and already runs `node --test tools/review-eval/`; a 648-line POSIX script is harder to test |
| Adopt | The monorepo's `refs` key and its JSON record per entry | The dashboard reads JSON; a line file would need a second parser in TypeScript |
| Adopt | quil's marker rule for the dialog: no marker shows nothing, and the marker is written at once | It is the only rule that keeps the history away from a fresh operator |
| Adapt | `refs` holds full references, `artyomsv/code-spire#568`, never a bare number | `~/.claude/rules/issue-references.md` |
| Adapt | Collection runs in a release pull request, not on a push to master | Releases here are a hand-pushed tag (v0.2.17 sits on a plain master commit), and master has a ruleset (`protect-default`) |
| Adapt | The marker is stored per operator on the server, not in a local file | A dashboard is opened from several browsers. See open question 1 |
| Drop | `audience`, `category`, `apps`, `breaking`, the registry, app release notes | One unit, one audience; the type `internal` already says "not for users" |
| Drop | quil's version bump from commit subjects | Commit subjects here are not conventional commits |
| Drop | An opt-out label | Neither reference has one. A file leaves a record a label does not |

## Fragments

Location and name: `changelog.d/<type>-<slug>.md` at the repository root. `<type>` is one of `added`,
`changed`, `deprecated`, `removed`, `fixed`, `security`, `internal`, `none`. `<slug>` starts with a
letter or digit, then `[A-Za-z0-9._-]`; the branch name is the easy unique choice.

```markdown
---
headline: A declined finding no longer closes the other open ones
refs: artyomsv/code-spire#568
---
- Recording a decline used to mark every other open finding of the review resolved.
  The others now stay open until a re-review settles them.
```

| Key | Rule |
|---|---|
| `headline` | Required on the six user-facing types, forbidden on `internal` and `none`. One line, at most 100 bytes, no control characters. The outcome for an operator, not the mechanism |
| `refs` | Optional. Comma-separated, each `owner/repo#N`. A bare `#N` is an error. Never a closing keyword |

The front matter is `key: value` lines between two `---` lines; an unknown key is an error. The body is
Markdown bullets with no `#`, `##` or `###` heading. `internal-*` has a body and no front matter.
`none-*` has any content and produces nothing. A fragment is a regular non-empty file (no symlink);
anything else in `changelog.d/` except `README.md` is refused. One pull request may add several.

The text follows the project rules: no product working name, and never "open source".

### Creating one

- By hand, from `changelog.d/README.md` (the rules above, with the example).
- `node tools/changelog/changelog.mjs new <type> <slug> --headline "…" [--refs owner/repo#N]` writes
  the file. It is a convenience; the README is the contract.
- The `/changelog` skill is not changed by this work (it lives in another repository).
  `CLAUDE.md` gains one line under Conventions that names `changelog.d/README.md`.

### The tool: `tools/changelog/changelog.mjs`

One file, no dependencies, the only place the grammar lives.

| Command | Does |
|---|---|
| `validate` | Every file in `changelog.d/` is a well-formed fragment |
| `gate --base <sha> --head <sha>` | When the diff holds a counted file, it must also ADD a fragment |
| `release <version> [--date YYYY-MM-DD]` | Validate, then write the release (below) and delete the fragments |
| `check-release <version>` | The newest recorded release is `<version>`, both generated files agree, and every pending fragment is valid; it names the pending ones and does not fail on them |
| `new …` | Writes a fragment |

Files that do not count for the gate: `docs/**`, `techdebt/**`, `tools/**`, `.github/**`, `.claude/**`,
`changelog.d/**`, `**/*.md`, `spire-ui/src/changelog/releases.json`, `**/src/test/**`, `spire-ui/src/**/*.test.*`, `spire-e2e/**`,
`spire-review-eval/**`, `spire-arch/**`. The list is one constant in the tool.

### Enforcement

A new job `changelog` in `.github/workflows/ci.yml`, on pull requests only, with `fetch-depth: 0`:
`node --test tools/changelog/`, then `validate`, then `gate` with the pull request's base and head.
It has no `paths:` filter (the monorepo's reason: a filtered required check stays pending).

Dependabot cannot write a fragment, and `dependabot-auto-merge.yml` merges its pull requests without a
person. The job skips `gate` (not `validate`) when the author is `dependabot[bot]`. Neither reference
has this case; it is new here. Dependency updates therefore reach no release section unless a person
adds a `security-*` fragment.

## Release-time collection

`release <version>` writes two files and deletes the fragments:

1. **`CHANGELOG.md`** (new, root). A header, a `<!-- changelog:releases -->` line, then one
   `## [0.2.18] - 2026-12-20` section per release, newest first, with `### Added` … `### Internal` in
   that order and each fragment's body under its heading. A release with only `none` fragments, or with
   none, reads `_No user-facing changes._`.
2. **`spire-ui/src/changelog/releases.json`**. The dashboard's data, newest first:

```json
{"releases": [
  {"version": "0.2.18", "date": "2026-12-20", "entries": [
    {"type": "fixed", "headline": "A declined finding no longer closes the other open ones",
     "refs": ["artyomsv/code-spire#568"]}
  ]}
]}
```

   Headlines only: `internal` and `none` are not written, and the body stays in `CHANGELOG.md`.
   The file is inside `spire-ui/` because the dashboard image builds with `./spire-ui` as its context
   (docker.yml and release.yml), so a root file would not reach it. It starts as `{"releases": []}`.

`release` refuses a version that is not `X.Y.Z`, one that is not greater than the newest recorded, and
one already recorded. It validates before it writes anything.

### How it fits release.yml

release.yml builds from the tagged commit, so the two files must be in that commit. The flow:

1. A person runs the workflow **release-pr** (`.github/workflows/release-pr.yml`, `workflow_dispatch`)
   with the input `version` (`0.2.18`). It checks out master, runs
   `node tools/changelog/changelog.mjs release 0.2.18`, commits the two files and the deletions
   (`git add -A -- changelog.d`) on the branch `release/v0.2.18`, pushes it and opens a pull request
   titled `Release 0.2.18` whose body is the version's section of `CHANGELOG.md`. A person merges it.
   That pull request counts no file (`CHANGELOG.md` is Markdown and `spire-ui/src/changelog/releases.json`
   is on the uncounted list), so the gate asks it for no fragment. The same command run locally, with a
   pull request opened by hand, stays the fallback.
2. Push the tag `v0.2.18` on the merge commit, as today.
3. release.yml's `gate` job gets a first step, on a tag only:
   `node tools/changelog/changelog.mjs check-release "${GITHUB_REF_NAME#v}"`. A tag on a commit that does not
   record that version as its newest section fails before any image is built; a fragment merged after
   the cut is named and passes. A manual (dry) run calls `validate` instead.
4. The `github-release` job writes the version's section of `CHANGELOG.md` to a file and passes it as
   the release body (`body_path`); `generate_release_notes` stays, so GitHub's list follows it.

docker.yml (`:edge`) is unchanged: an edge image carries the last released `releases.json`, and
pending fragments are not shown anywhere.

### The release-pr workflow and its token

GitHub starts no workflow for a pull request that the workflow's own `GITHUB_TOKEN` opened or pushed,
so a release pull request opened with it would get no CI and no review. The workflow therefore uses
the repository secret **`RELEASE_PR_TOKEN`**: a fine-grained personal access token limited to
`artyomsv/code-spire`, with Contents read and write and Pull requests read and write, and an expiry
the operator chooses. Checkout, push and `gh pr create` all use it; the job's own `permissions:` is
`contents: read`. A missing secret fails the first step with one sentence naming the secret.

The workflow refuses, before it writes anything: a version that is not `X.Y.Z`, a branch
`release/v<version>` that already exists on the remote, and everything `release` refuses. It never
tags and never merges. A GitHub App token is the alternative; it rotates itself but needs an app
installed, which no workflow here uses today.

## How the dashboard gets the data

**Chosen: bundled at build time.** `releases.json` is imported by the dashboard and loaded as a
separate chunk (`import()`), so the first paint does not carry it. A bundle is by definition at least
as new as every release it lists (quil's argument for embedding), there is no endpoint, no failure
state and no polling, and the live-data convention is not touched: this is not server data.

**The running version** for this feature is the newest `version` in the bundled file, not `/api/me`'s
`version`. The dashboard image receives no `SPIRE_VERSION` build argument (only the root Dockerfile
does), `/api/me` names the orchestrator, and on an edge build it is `0.0.0-edge.<sha7>`, which cannot be
compared. The bundled file's newest release changes exactly when a release is deployed, which is the
event the dialog is for. The rail keeps showing `/api/me`'s version (`RailFoot`), unchanged.

**Alternative, not chosen:** the orchestrator serves `GET /api/changelog` from a classpath resource.
It ties the notes to the version the rail shows, but it adds an endpoint and a read to cache, and during
a rolling upgrade it can announce dashboard changes the browser does not have yet.

A tab opened before an upgrade keeps its old bundle and shows nothing new until it is reloaded.

## Where "last seen" is stored

**Chosen: on the server, per operator.** `operator_seen` (V41) already has one row per OIDC subject,
written by `/api/me`. A migration (the next free number; 142 is the newest on master) adds
`changelog_seen_version VARCHAR(32)`, null by default.

- `AuthResource.Me` gains `changelogSeenVersion` (empty when unknown). `useMe` already reads it once
  per page load, so no new read exists.
- `PUT /api/me/changelog-seen` with `{"version": "0.2.18"}`: viewer or admin; refuses anything that is
  not `X.Y.Z` (400); stores it only when it is greater than the stored one; answers 204. The value is a
  display marker and grants nothing.
- Authentication off (dev and test), or a subject the directory does not record (a subject that is an
  email): there is no row, the answer is always empty, and the dialog never opens. The page still works.

**Alternative, not chosen:** `localStorage`. No backend change, but the dialog returns in every
browser and after every cleared profile, and the dashboard stores nothing in `localStorage` today
(only `sessionStorage`, in `auth.ts` and `authLog.ts`).

## The "What's new" dialog

Component `WhatsNewDialog`, mounted once in `App` after the session is known; logic in a pure module
`changelog/whatsNew.ts` (`compareVersions`, `releasesAfter`, `groupEntries`).

Trigger, in order:

1. `me` is signed in, the route is not `/changelog`, and the bundled file has a newest release `N`.
2. `changelogSeenVersion` is empty: send the PUT with `N` and show nothing (a fresh operator, or the
   first load after this feature ships).
3. It is unparseable, or `N` is not greater than it: show nothing.
4. Otherwise take the releases with `seen < version <= N` that have entries. None: send the PUT, show
   nothing. Some: open the dialog.

Content: the title "What's new", a line "0.2.16 → 0.2.18 · 2 releases", then headlines grouped as
**Added**, **Changed** (with deprecated and removed), **Security**, **Fixed**, newest release first
inside a group, identical headlines once. At most 8 lines per group, then "and N more". A link
"All changes" goes to `/changelog`. One button, "Got it".

Dismissal: the button, Esc, the close icon and the link all close it and send the PUT with `N`. A
failed PUT is not shown and not retried; the dialog returns on the next page load. Opening
`/changelog` sends the same PUT, so the page counts as having seen it.

Accessibility: `role="dialog"`, `aria-modal="true"`, `aria-labelledby` on the title; focus moves to
"Got it" on open and returns to the page on close; Tab stays inside; each group is a heading with a
list; the close icon is a lucide `X` with `aria-label="Close"`, not a character. It uses the existing
`modal-overlay` and `modal` classes. A click on the overlay does not close it, so a stray click cannot
spend the one showing.

`spire-ui/docs/WIDGETS.md` gains a row: an announcement is this centred dialog; it is not a `SidePanel`.

## The changelog page

- Route `/changelog`, readable by viewers (no `RequireRole`); `routeTitles.ts` gains
  `['/changelog', 'Changelog']`.
- Top bar: an `iconbtn` link with the lucide icon **`ScrollText`** (present in the installed
  `lucide-react`), `Tooltip` and `aria-label` "Changelog", placed between Register PR and
  `AttentionBell`. No rail entry and no unread dot: the dialog is the notice.
- Layout: one card per release, newest first: version in `mono`, the date, then the four groups with
  their headlines. Each ref is shown as its text (`artyomsv/code-spire#568`) and links to GitHub. A
  release with no entries reads "No user-facing changes". The release the operator has not seen yet
  (when they arrive from the dialog) is not marked.
- Empty file: "No releases recorded yet". This is what the page shows until the first release cut
  with this feature.
- Filters: none in the first version. Twenty releases of a few lines each read without one.

## Tests

- **Tool** (`tools/changelog/test/*.test.mjs`, `node --test`, in the new CI job): name grammar; each
  front-matter rule; a bare `#N` in `refs`; symlink, empty file, stray file; `gate` with counted and
  uncounted paths and with a modified (not added) fragment; `release` output for both files, section
  order, deletion, the three refusals; `check-release` with a fragment merged after the cut and with a wrong version.
- **UI** (vitest): `whatsNew.test.ts` for compare, window and grouping; `WhatsNewDialog.test.tsx` for
  the four trigger branches, the PUT on each way of closing, and focus; `ChangelogPage.test.tsx` for
  order, the empty state and the PUT; `App.routes.test.tsx` and the title table for `/changelog`; a
  contract test that the real `releases.json` parses to the declared interface and is newest first.
- **Backend** (`spire-orchestrator`): `Me` carries the stored value; the PUT refuses a malformed
  version, an anonymous caller and a caller with no operator role; a lower version does not replace a
  higher one; authentication off stores nothing. The migration runs in the existing Flyway tests.
- **Workflows** (`spire-arch`, beside `DockerImagesReportTheirVersionTest`): release.yml's `gate` job
  calls `check-release` before its first build step; release-pr.yml's checkout, push and
  `gh pr create` use `secrets.RELEASE_PR_TOKEN` and never `GITHUB_TOKEN`.

Nothing is run on the host; CI runs all of it on the pull request.

## Mutation checks

Break each line, expect exactly one named test to fail:

1. The gate accepts a modified fragment as a new one.
2. `validate` accepts a bare `#N` in `refs`.
3. `validate` accepts a headline on `internal`, and a missing headline on `fixed`.
4. `release` keeps the fragments (the monorepo's old defect: they are released again every time).
5. `release` writes `internal` entries into `releases.json`.
6. `check-release` fails on a valid fragment merged after the cut (the version could never be tagged).
7. The empty marker opens the dialog (the fresh-operator rule).
8. The window includes the seen version itself (`<=` for `<`).
9. The dialog opens on `/changelog`.
10. Closing with Esc sends no PUT.
11. The PUT stores a lower version over a higher one.
12. The PUT accepts a viewer-less token (no operator role).
13. The gate counts `spire-ui/src/changelog/releases.json` (a release pull request would need a fragment).
14. release-pr.yml pushes or opens the pull request with `GITHUB_TOKEN` (no CI would run on it).

## Decisions (2026-12-16, operator)

1. **"Last seen" is stored on the server** (`operator_seen`), as designed.
2. **No backfill** of v0.2.0 to v0.2.17. The page starts empty and fills from the next release.
3. **The release pull request is opened by the release-pr workflow** with `RELEASE_PR_TOKEN`; the
   local command stays the fallback.

## Build order

1. `tools/changelog/changelog.mjs` with `validate`, `gate`, `new` and its tests; `changelog.d/README.md`;
   the CI job; this pull request's own fragment. From here every pull request needs one.
2. `release` and `check-release`, `CHANGELOG.md` with its marker, the empty `releases.json`, the
   release.yml step and the release body; the release-pr workflow; the `spire-arch` tests.
3. The page: `whatsNew.ts`, `ChangelogPage`, the route, the title and the top-bar icon; WIDGETS.md.
4. The marker: migration, `Me` field, the PUT.
5. `WhatsNewDialog` and its mount in `App`.
6. Docs: `CLAUDE.md` (Conventions line and status), `docs/HISTORY.md`, and `docs/UNVERIFIED.md` with
   what no run has shown: a real release through `check-release`, and the dialog after a real upgrade.

Steps 1 and 2 can ship before any UI. The dialog first appears at the second release cut after step 5:
the first one only writes each operator's marker.
