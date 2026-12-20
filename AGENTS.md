# Rules for a build agent

These are the rules a change must meet so that its pull request is green in CI. The full
conventions are in `CLAUDE.md`, `CONTRIBUTING.md` and `.codespire` (the reviewer's rules). Read the
part of `CLAUDE.md` that covers the module you change.

The reference Codex image has Node 22 but no JDK and no Gradle, so CI runs the Java build and the
Gradle tests. Write those tests and the fragment with care; nobody will run them before CI does.
The dependency-free Node checks do run here; run them when you change their code, for example
`node --test tools/changelog/`. A custom agent image may carry the whole toolchain.

## 1. Changelog fragment (CI job `changelog`)

- A change to shipped code adds one NEW file `changelog.d/<type>-<slug>.md`. The rules are in
  `changelog.d/README.md`; read it before you write one.
- `<type>` is `added`, `changed`, `deprecated`, `removed`, `fixed`, `security`, `internal` or `none`.
  `<slug>` starts with a letter or digit; then letters, digits, `.`, `_`, `-`; no `/`. Use the last part of the branch name, for example
  `work-123` for `spire/work-123`.
- The six user-facing types start with front matter: `headline:` (required, one line, at most
  100 bytes, the outcome for an operator) and optional `refs:`, a comma-separated list of `owner/repo#N` references
  (`refs: artyomsv/code-spire#10, example/other-repo#42`). No other key.
  The body is Markdown bullets with no heading.
- An `internal` fragment has no front matter, only a body.
- Nothing an operator would notice: add `changelog.d/none-<slug>.md` that contains
  `No user-facing change.` An empty file fails validation.
- Never edit `CHANGELOG.md` or `spire-ui/src/changelog/releases.json`. The release writes them.
- No fragment is needed for `docs/`, `techdebt/`, `tools/`, `.github/`, `.claude/`, any `*.md`,
  paths under `src/test/`, `spire-ui/src/**/*.test.*`, `spire-e2e/`, `spire-review-eval/` and
  `spire-arch/` (`UNCOUNTED` in `tools/changelog/changelog.mjs`). Check that a path matches one of
  them: `src/testFixtures/` is counted and needs a fragment.
- You may check the folder with `node tools/changelog/changelog.mjs validate`.

## 2. Tests

- Every change comes with tests. A bug fix comes with a test that fails without the fix.
- Find the existing tests of every class you change and update them when their expectation changes
  (for example `GateResourceTest` when a work-item gate response changes).
- Guard tests that a new change often breaks:
  - `WorkItemChangeCoverageTest`: a table that a work-item read starts to use needs a decision there
    (a change-feed trigger in a migration, or an `exempt` entry with its reason).
  - `ContractSchemaSnapshotTest`: when the rendered schema changes, update
    `spire-contract/src/test/resources/contract-schema.txt` in the same change. It renders only the
    records under `ROOTS` and `NESTED`; a nested record outside them (`ReviewResult`, `Finding`) has
    no entry. To cover one, add it to `NESTED` and update the snapshot; never edit the file alone.
    Add a field through a wither that lists every component.
  - The arch tests in `spire-arch` (`PureModulesAreFrameworkFreeTest`, `CoreIsProviderNeutralTest`
    and the others): no framework import in `spire-contract` or `spire-diff`, no provider name in core.
- A test fake of a saga port overrides every method the new path reaches.
- Dashboard (`spire-ui`): tests are vitest, `*.test.ts(x)` beside the file; CI also runs `tsc --noEmit`.

## 3. Issues, pull requests, commits

- Name an issue or pull request as `owner/repo#N` (`artyomsv/code-spire#123`), never a bare `#N`.
- Never put `close`, `closes`, `fix`, `fixes`, `resolve` or `resolves` before an issue number.
- Do not mention AI, an agent or a model as an author in commits or pull requests.

## 4. Paths you must not change

- Keep `.github/**`, `deploy/**`, `devops/**` and `**/security/**` out of automated changes to this
  repository.
- The publisher refuses a branch that touches a CI path in `ProtectedPaths.CI_FLOOR`, a composite
  action (`action.yml`, `action.yaml`) at any depth included, or a path of the active protected-path
  profile. A build that touches one finishes, and then its branch is refused.

## 5. Docs travel with the change

- A behaviour change updates its docs in the same change: the doc under `docs/` that describes it,
  and `docs/UNVERIFIED.md` for anything not proven live. A doc under a protected path (`deploy/README.md`)
  is out of bounds: name it in the pull request instead.
- Never call this project "open source"; it is source-available.
- Commit subject: imperative, at most 72 characters.
