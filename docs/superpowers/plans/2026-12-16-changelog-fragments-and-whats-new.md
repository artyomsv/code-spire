# Changelog fragments, "What's new" and the changelog page: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every pull request adds a changelog fragment; a release turns them into `CHANGELOG.md` and a JSON file the dashboard bundles; each operator sees a one-time "What's new" dialog after an upgrade and a `/changelog` page from a top-bar icon.

**Architecture:** One dependency-free Node tool (`tools/changelog/changelog.mjs`) owns the fragment grammar, the PR gate and the release step. A `workflow_dispatch` workflow opens the release pull request with a fine-grained token; release.yml checks the tagged commit. The dashboard imports `releases.json` as a lazy chunk; the last seen version is one new column on `operator_seen`, read through `/api/me` and written by `PUT /api/me/changelog-seen`.

**Tech Stack:** Node 26 (`node --test`), GitHub Actions, Java 25 / Quarkus / Flyway / Postgres, React + React Query + vitest, lucide-react.

**Spec:** `docs/superpowers/specs/2026-12-16-changelog-fragments-and-whats-new-design.md` (read it first; this plan does not repeat its rules).

## Global Constraints

- **No local builds or tests** (`~/.claude/rules/no-local-builds.md`): no `node --test`, `npm test`, `npx tsc`, `./gradlew` on the host. Every "verify" step below means: push the branch, then `gh pr checks <n> --watch`, and on red `gh run view <run-id> --log-failed`. Read the named test in the log.
- One pull request for the whole plan (memory: one PR at a time). Open it, not as a draft, after Task 1's first commit.
- Issue and PR references in commits, PR text and fragments: `artyomsv/code-spire#N`, never a bare `#N`. No closing keywords. No AI attribution lines.
- No new user-visible occurrence of the product working name. Never "open source".
- Icons: lucide-react only, never emoji. Header icon: `ScrollText`. Close icon: `X`.
- Fragment types, exact order: `added changed deprecated removed fixed security internal none`. Headline max 100 bytes.
- Version format `X.Y.Z` (digits only), compared numerically per part.
- Migration number: `V143` (V142 is the newest on master; re-check before committing).
- The release-pr secret name: `RELEASE_PR_TOKEN`.
- Data files hold no invented releases: `releases.json` starts as `{"releases": []}` and `CHANGELOG.md` with no section (`no-synthetic-data`). Test fixtures live in temp dirs or test files only.

## Review Focus

1. **`0.2.10` vs `0.2.9`.** A string compare puts 0.2.10 first. Pinned in Task 4 (`compareVersions`) and Task 2 (`release` refuses a lower version).
2. **The release pull request trips the gate.** It changes `releases.json` and deletes fragments; it must need no fragment. Pinned in Task 1 (`gate` with only `releases.json`, `CHANGELOG.md` and deleted fragments passes).
3. **A tag like `v0.2.18-rc1`.** `check-release` must fail with one sentence naming the format, not a stack trace. Pinned in Task 2.
4. **Two tabs, or a stale tab, send an older version after a newer one.** The server keeps the higher. Pinned in Task 6 (`lowerVersionDoesNotReplaceHigher`).
5. **Authentication off (dev stack).** `/api/me` has no subject; the dialog must never open and the page must still render. Pinned in Task 7 (`noDialogWhenAuthDisabled`) and Task 6 (`authOffStoresNothing`).

---

### Task 1: The fragment tool, the gate and the CI job

**Files:**
- Create: `tools/changelog/changelog.mjs`, `tools/changelog/test/validate.test.mjs`, `tools/changelog/test/gate.test.mjs`, `changelog.d/README.md`, `changelog.d/added-changelog-whats-new.md`
- Modify: `.github/workflows/ci.yml` (new job `changelog`), `CLAUDE.md` (one Conventions line naming `changelog.d/README.md`)

**Interfaces:**
- Produces (exported from `changelog.mjs`, also used by Task 2):
  - `TYPES: readonly string[]` (the eight types, in order); `USER_TYPES` (the first six).
  - `parseFragment(fileName: string, text: string): Fragment` where `Fragment = { type, slug, headline: string|null, refs: string[], body: string }`; throws `ChangelogError` whose `.problems: string[]` each name the file.
  - `readFragments(dir: string): Fragment[]` — refuses symlinks, empty files, and any entry except `README.md` that is not a fragment name.
  - `isCounted(path: string): boolean` — false for the uncounted list in the spec (one exported constant `UNCOUNTED`, including `spire-ui/src/changelog/releases.json`).
  - `gate(changes: {status: 'A'|'M'|'D'|'R', path: string}[]): {ok: boolean, reason: string}`.
  - CLI: `validate`, `gate --base <sha> --head <sha>` (runs `git diff --name-status --no-renames <base>...<head>`), `new <type> <slug> --headline "…" [--refs …]`. Exit 0 on success, 1 with problems on stderr, 2 on usage error.

- [ ] **Step 1: Write the failing tests** (`node:test` + `node:assert/strict`, fixtures written to `fs.mkdtempSync(os.tmpdir())`):
  - `validate.test.mjs`: `accepts a fixed fragment with headline and refs`; `refuses fixed without headline`; `refuses internal with a headline`; `refuses a bare #N in refs` (`refs: #568`); `refuses an unknown key`; `refuses a headline over 100 bytes`; `refuses a heading in the body`; `refuses a symlink`; `refuses an empty file`; `refuses a stray file` (`notes.txt`); `ignores README.md`; `accepts none with any content`.
  - `gate.test.mjs`: `passes when only uncounted files change`; `fails when a counted file changes with no new fragment`; `passes when a counted file changes with an added fragment`; `a modified fragment is not a new one` (status `M` on `changelog.d/fixed-x.md` + a counted file → fails); `the release pull request needs no fragment` (`M CHANGELOG.md`, `M spire-ui/src/changelog/releases.json`, `D changelog.d/fixed-x.md` → ok).
- [ ] **Step 2: Implement `changelog.mjs`** to the spec's "Fragments" and "The tool" sections. Front matter: `key: value` lines between the first two `---` lines. Main guard: run the CLI only when `import.meta.url` is the entry file, so tests can import it.
- [ ] **Step 3: Write `changelog.d/README.md`** (the rules and the spec's example) and this PR's own fragment `added-changelog-whats-new.md` (headline: `A "What's new" dialog after an upgrade and a changelog page`; no `refs` until the PR number is known, then add `artyomsv/code-spire#<n>`).
- [ ] **Step 4: Add the CI job** `changelog` to ci.yml: `ubuntu-latest`, `timeout-minutes: 5`, checkout with `fetch-depth: 0`, setup-node `'26'` (same pinned SHA as the `ui` job), then `node --test tools/changelog/`, `node tools/changelog/changelog.mjs validate`, and a gate step `if: github.event_name == 'pull_request' && github.event.pull_request.user.login != 'dependabot[bot]'` running `gate --base ${{ github.event.pull_request.base.sha }} --head ${{ github.event.pull_request.head.sha }}`. No `paths:` filter.
- [ ] **Step 5: Commit, push, open the PR** (normal, not draft). Commit: `Add changelog fragments and a pull request gate`. Body names the spec. Then run `node "$HOME/.claude/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>` from dotai's real path (memory: pr-review script real path).
- [ ] **Step 6: Verify in CI:** job `changelog` green, and its log lists every test name from Step 1 as passed.

### Task 2: `release`, `check-release` and release.yml

**Files:**
- Modify: `tools/changelog/changelog.mjs`, `.github/workflows/release.yml`
- Create: `tools/changelog/test/release.test.mjs`, `CHANGELOG.md`, `spire-ui/src/changelog/releases.json`, `spire-arch/src/test/java/dev/codespire/arch/ReleaseChecksTheChangelogTest.java`

**Interfaces:**
- Consumes: `readFragments`, `TYPES` (Task 1).
- Produces:
  - `release(root: string, version: string, date: string): void` — writes `CHANGELOG.md` and `spire-ui/src/changelog/releases.json` under `root`, deletes the fragments. Refuses (throws `ChangelogError`, writes nothing) a non-`X.Y.Z` version, a version not greater than the newest recorded, an already recorded one, or any invalid fragment.
  - `checkRelease(root: string, version: string): void` — throws when a fragment is pending, when the newest release in `releases.json` is not `version`, when `CHANGELOG.md` has no `## [<version>]` section, or when the two files list different versions.
  - `sectionOf(root: string, version: string): string` and CLI `section <version>` — prints that version's `CHANGELOG.md` section (used by release.yml and Task 3).
  - `releases.json` shape: `{"releases":[{"version","date","entries":[{"type","headline","refs":[]}]}]}`, newest first, `internal` and `none` omitted.

- [ ] **Step 1: Write the failing tests** in `release.test.mjs`: `writes both files and deletes the fragments`; `orders sections Added, Changed, Deprecated, Removed, Fixed, Security, Internal`; `a release of only none fragments reads No user-facing changes`; `releases.json omits internal and none`; `newest release first after two releases`; `refuses 0.2.9 after 0.2.10`; `refuses an already recorded version`; `refuses 0.2.18-rc1 with a message naming X.Y.Z`; `writes nothing when a fragment is invalid`; `check-release fails with a pending fragment`; `check-release fails for a version that is not the newest`; `section prints only that version`.
- [ ] **Step 2: Implement** `release`, `checkRelease`, `sectionOf` and the CLI commands `release <version> [--date YYYY-MM-DD]` (default: today in UTC), `check-release <version>`, `section <version>`.
- [ ] **Step 3: Create the empty data files:** `CHANGELOG.md` (a two-line header, then `<!-- changelog:releases -->`, nothing after) and `spire-ui/src/changelog/releases.json` = `{"releases": []}`.
- [ ] **Step 4: Change release.yml.** In `gate`, after checkout: setup-node `'26'`, then `if: env.DRY_RUN != 'true'` → `node tools/changelog/changelog.mjs check-release "${GITHUB_REF_NAME#v}"`; on a dry run → `validate`. In `github-release`: a step writing `node tools/changelog/changelog.mjs section "${GITHUB_REF_NAME#v}" > dist/notes.md` (dry run: an empty file), and `body_path: dist/notes.md` on the release action; keep `generate_release_notes: true`. Rewrite the comment above the action that says notes come from commits only.
- [ ] **Step 5: Write `ReleaseChecksTheChangelogTest`** (read the YAML as text like `DockerImagesReportTheirVersionTest`): `gateRunsCheckReleaseBeforeTheFirstBuild` (the `check-release` line's index in the `gate` job is lower than the first `docker`/`gradle` step's) and `releaseBodyComesFromTheChangelog` (`body_path:` present in `github-release`).
- [ ] **Step 6: Commit** `Collect changelog fragments at release time`, push, verify in CI: `changelog` job lists the Step 1 tests passed; the `spire-arch` tests appear in the fast tier log as passed.

### Task 3: The release-pr workflow

**Files:**
- Create: `.github/workflows/release-pr.yml`, `spire-arch/src/test/java/dev/codespire/arch/ReleasePrUsesItsOwnTokenTest.java`
- Modify: `docs/CICD-AND-PACKAGING.md` (a new numbered section "Cutting a release", after the release.yml dry-run section: run release-pr, merge, push the tag; the token's scope and how to create it; the local fallback)

**Interfaces:**
- Consumes: CLI `release`, `section` (Task 2).

- [ ] **Step 1: Write the workflow:** `on: workflow_dispatch` with input `version` (required, string); `permissions: contents: read`; `concurrency: release-pr`. Steps: fail with `RELEASE_PR_TOKEN is not set: see docs/CICD-AND-PACKAGING.md` when `secrets.RELEASE_PR_TOKEN` is empty; refuse a version not matching `^[0-9]+\.[0-9]+\.[0-9]+$`; checkout `master` with `token: ${{ secrets.RELEASE_PR_TOKEN }}`; refuse when `git ls-remote --heads origin release/v$VERSION` prints anything; setup-node `'26'`; `node tools/changelog/changelog.mjs release "$VERSION"`; commit as `github-actions[bot]` with message `Release $VERSION`, `git add -A -- changelog.d CHANGELOG.md spire-ui/src/changelog/releases.json`; push `release/v$VERSION`; `gh pr create --base master --head release/v$VERSION --title "Release $VERSION" --body-file <(node tools/changelog/changelog.mjs section "$VERSION")` with `GH_TOKEN: ${{ secrets.RELEASE_PR_TOKEN }}`. Pass the input through `env:`, never `${{ }}` inside `run:` (injection).
- [ ] **Step 2: Write `ReleasePrUsesItsOwnTokenTest`:** `checkoutAndPrUseTheReleaseToken` (checkout `token:` and `GH_TOKEN:` are `secrets.RELEASE_PR_TOKEN`); `neverUsesGithubToken` (no `GITHUB_TOKEN` / `github.token` in the file); `inputReachesShellOnlyThroughEnv` (no `${{ inputs.version }}` or `${{ github.event.inputs` inside a `run:` block).
- [ ] **Step 3: Write the doc section.**
- [ ] **Step 4: Commit** `Open the release pull request from a workflow`, push, verify the three tests pass in the CI log. The workflow itself cannot run until it is on master (dispatch reads the default branch): record that in Task 8's UNVERIFIED entry.

### Task 4: The dashboard's changelog model

**Files:**
- Create: `spire-ui/src/changelog/whatsNew.ts`, `spire-ui/src/changelog/whatsNew.test.ts`, `spire-ui/src/changelog/releases.contract.test.ts`

**Interfaces:**
- Produces:
  - `interface ChangelogEntry { type: 'added'|'changed'|'deprecated'|'removed'|'fixed'|'security'; headline: string; refs: string[] }`
  - `interface ChangelogRelease { version: string; date: string; entries: ChangelogEntry[] }`
  - `compareVersions(a: string, b: string): number | null` — `null` when either is not `X.Y.Z`.
  - `releasesAfter(releases: ChangelogRelease[], seen: string, newest: string): ChangelogRelease[]` — `seen < version <= newest`, with entries only.
  - `interface EntryGroup { label: 'Added'|'Changed'|'Security'|'Fixed'; headlines: string[] }` and `groupEntries(releases: ChangelogRelease[]): EntryGroup[]` — that label order, deprecated and removed under Changed, duplicates once, empty groups left out.
  - `type WhatsNewDecision = { kind: 'none' } | { kind: 'mark'; version: string } | { kind: 'show'; version: string; from: string; releases: ChangelogRelease[] }` and `decideWhatsNew(input: { signedIn: boolean; path: string; seen: string; releases: ChangelogRelease[] }): WhatsNewDecision` — the spec's four trigger steps.
  - `loadReleases(): Promise<ChangelogRelease[]>` — `(await import('./releases.json')).default.releases`.

- [ ] **Step 1: Write the failing tests** in `whatsNew.test.ts`: `0.2.10 is greater than 0.2.9`; `an rc version does not parse`; `window excludes the seen version and includes the newest`; `window skips releases with no entries`; `groups in Added, Changed, Security, Fixed order`; `deprecated and removed fold into Changed`; `identical headlines appear once`; decisions: `not signed in → none`, `on /changelog → none`, `empty seen → mark newest`, `seen equals newest → none`, `unparseable seen → none`, `newer releases with no entries → mark`, `newer releases with entries → show`, `no releases → none`. `releases.contract.test.ts`: `the real releases.json parses and is newest first` (read with `node:fs`, see CLAUDE.md's `?raw` gotcha; every version parses; each `compareVersions(r[i], r[i+1]) > 0`).
- [ ] **Step 2: Implement `whatsNew.ts`.**
- [ ] **Step 3: Commit** `Model the changelog releases in the dashboard`, push, verify in the `dashboard` job log.

### Task 5: The changelog page and the header icon

**Files:**
- Create: `spire-ui/src/changelog/ChangelogPage.tsx`, `spire-ui/src/changelog/ChangelogPage.test.tsx`
- Modify: `spire-ui/src/App.tsx` (route `/changelog`, an `iconbtn` link with `ScrollText` between Register PR and `<AttentionBell />`), `spire-ui/src/routeTitles.ts` (`['/changelog', 'Changelog']`), `spire-ui/src/App.routes.test.tsx`, `spire-ui/docs/WIDGETS.md`

**Interfaces:**
- Consumes: `loadReleases`, `groupEntries`, types (Task 4).
- Produces: `ChangelogPage(props: { onSeen?: (newest: string) => void })` — Task 7 passes `onSeen`. Releases are read with `useQuery({ queryKey: ['changelog', 'releases'], queryFn: loadReleases, staleTime: Infinity })`.

- [ ] **Step 1: Write the failing tests:** `ChangelogPage.test.tsx` (render through `renderWithQuery`, mock `loadReleases`): `shows releases newest first with version and date`; `shows No releases recorded yet for an empty file`; `a release with no entries reads No user-facing changes`; `a ref renders as its text and links to github.com/artyomsv/code-spire/issues/<N>` (GitHub redirects issue URLs to pulls); `calls onSeen with the newest version once`. `App.routes.test.tsx`: `/changelog renders the changelog page for a viewer`; `the header has a Changelog link to /changelog`.
- [ ] **Step 2: Implement** the page (one card per release, `mono` version, the four groups as headings with lists), the route without `RequireRole`, the title, the icon link with `Tooltip label="Changelog"` and `aria-label="Changelog"`.
- [ ] **Step 3: Add the WIDGETS.md row:** an announcement is a centred dialog (`modal-overlay` + `modal`), not a `SidePanel`; the changelog page and where its data comes from.
- [ ] **Step 4: Commit** `Add the changelog page and its header icon`, push, verify in CI.

### Task 6: The last-seen marker on the server

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V143__operator_changelog_seen.sql`, `spire-orchestrator/src/main/java/dev/codespire/orchestrator/operator/ReleaseVersion.java`, `spire-orchestrator/src/test/java/dev/codespire/orchestrator/operator/ReleaseVersionTest.java`, `spire-orchestrator/src/test/java/dev/codespire/orchestrator/security/AuthResourceChangelogSeenTest.java`
- Modify: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/operator/OperatorDirectory.java`, `spire-orchestrator/src/main/java/dev/codespire/orchestrator/security/AuthResource.java`

**Interfaces:**
- Produces:
  - Migration: `ALTER TABLE operator_seen ADD COLUMN changelog_seen_version VARCHAR(32);` (null default).
  - `ReleaseVersion.parse(String): Optional<ReleaseVersion>` (record of three `int`s, `Comparable`).
  - `OperatorDirectory.changelogSeen(String subject): String` — empty when no row, null column or blank subject; never throws (log and return empty, like `seen`).
  - `OperatorDirectory.markChangelogSeen(String subject, ReleaseVersion version): void` — in one transaction, `SELECT … FOR UPDATE`, store only when greater than the stored value; no row → nothing.
  - `AuthResource.Me` gains a last component `String changelogSeenVersion` (empty unless signed in with a subject).
  - `@PUT @Path("/me/changelog-seen") @Consumes(JSON) @RolesAllowed({"spire-viewer", "spire-admin"})` taking `record ChangelogSeen(String version)`: 400 when `ReleaseVersion.parse` is empty; 204 otherwise.

- [ ] **Step 1: Write the failing tests:** `ReleaseVersionTest`: `parsesDigitsOnly`, `refusesRcSuffix`, `comparesNumerically` (0.2.10 > 0.2.9). `AuthResourceChangelogSeenTest` (`@QuarkusTest`, follow `AuthResourceOperatorSeenTest`'s identity setup): `meCarriesTheStoredVersion`, `putStoresAVersion`, `lowerVersionDoesNotReplaceHigher`, `malformedVersionIs400`, `anonymousCallerIsRefused`, `callerWithNoOperatorRoleIsRefused`, `authOffStoresNothing`.
- [ ] **Step 2: Implement** the migration, `ReleaseVersion`, the two directory methods, the `Me` field (update every `new Me(` site) and the PUT.
- [ ] **Step 3: Commit** `Store the last changelog version each operator saw`, push, verify the named tests in the `services-orchestrator` job log, and that the Flyway tests pass with V143.

### Task 7: The "What's new" dialog

**Files:**
- Create: `spire-ui/src/changelog/WhatsNewDialog.tsx`, `spire-ui/src/changelog/WhatsNewDialog.test.tsx`
- Modify: `spire-ui/src/auth.ts` (`Me.changelogSeenVersion: string`), `spire-ui/src/api.ts` (`markChangelogSeen(version: string): Promise<void>`, `PUT /api/me/changelog-seen`, errors swallowed), `spire-ui/src/App.tsx` (mount `<WhatsNewDialog me={me} />` once after the session is known; pass `onSeen={markChangelogSeen}` to `ChangelogPage`)

**Interfaces:**
- Consumes: `decideWhatsNew`, `groupEntries`, `loadReleases` (Task 4); `ChangelogPage.onSeen` (Task 5); the PUT (Task 6).
- Produces: `WhatsNewDialog(props: { me: Me | null })`.

- [ ] **Step 1: Write the failing tests** in `WhatsNewDialog.test.tsx` (mock `loadReleases`, spy `markChangelogSeen`): `empty marker sends the PUT and shows nothing`; `seen equals newest shows nothing and sends nothing`; `newer releases open the dialog with the range line` (`0.2.16 → 0.2.18 · 2 releases`); `not shown on /changelog`; `noDialogWhenAuthDisabled` (`me.authEnabled === false`); `Got it, Esc, the close icon and All changes each send the PUT with the newest version` (four tests); `an overlay click does not close it`; `focus moves to Got it and Tab stays inside`; `a group shows at most 8 lines then and N more`; `a failed PUT closes the dialog without an error`.
- [ ] **Step 2: Implement** the dialog to the spec's "What's new" section (`role="dialog"`, `aria-modal`, `aria-labelledby`, lucide `X` with `aria-label="Close"`, existing `modal-overlay`/`modal` classes), and the `auth.ts`, `api.ts`, `App.tsx` changes.
- [ ] **Step 3: Commit** `Show what changed once after an upgrade`, push, verify in the `dashboard` job log.

### Task 8: Documentation

**Files:** `CLAUDE.md` (Status bullet: built, not live-proven), `docs/HISTORY.md` (a new entry), `docs/UNVERIFIED.md` (entry "Changelog and What's new": no real release has run release-pr or `check-release`; the dialog after a real upgrade; the `RELEASE_PR_TOKEN` scope never exercised; the first release only writes markers), `docs/DECISIONS.md` only if an ADR is the project's habit for a new workflow (check the last three ADRs).

- [ ] **Step 1: Write the four entries.** No date or count that was not measured.
- [ ] **Step 2: Commit** `Document changelog fragments and What's new`, push.

### Task 9: Mutation checks, then the final review

The spec's 14 mutation checks, batched so one CI run proves several. CI cancels a run on a new push to the same ref (`concurrency: cancel-in-progress`), so wait for each run to finish.

- [ ] **Step 1: Batch A (tool, mutants 1–6 and 13):** one commit with all seven mutants. Expected: the `changelog` job fails exactly these tests: `a modified fragment is not a new one`, `refuses a bare #N in refs`, `refuses internal with a headline`, `refuses fixed without headline`, `writes both files and deletes the fragments`, `releases.json omits internal and none`, `check-release fails with a pending fragment`, `the release pull request needs no fragment`. Any test passing with its mutant in place is a gap: write the discriminating test. `git revert` the commit.
- [ ] **Step 2: Batch B (UI and backend, mutants 7–12 and 14):** expected failures: `empty marker sends the PUT and shows nothing`, `window excludes the seen version and includes the newest`, `not shown on /changelog`, the Esc test, `lowerVersionDoesNotReplaceHigher`, `callerWithNoOperatorRoleIsRefused`, `neverUsesGithubToken`. Revert.
- [ ] **Step 3: Record** the mutation table in the PR body. Set `review: requested` with the pr-review script, and wait for the reviewer.

### Task 10: Live check on the local stack, then merge on the operator's word

- [ ] **Step 1:** On the local dev stack only (never `spired.dev`), with this branch: the header icon opens `/changelog`, which reads "No releases recorded yet"; `/api/me` returns `changelogSeenVersion: ""`; no dialog opens. The dialog cannot be shown live until a real release exists (no invented releases).
- [ ] **Step 2:** Report to the operator; merge only on their word. After merge: they create `RELEASE_PR_TOKEN`, run release-pr for the next version, and the first real release closes the UNVERIFIED entry's first half.
