# Rules for a build agent

These are the rules a change must meet so that its pull request is green in CI. The full
conventions are in `CLAUDE.md`, `CONTRIBUTING.md` and `.codespire` (the reviewer's rules). Read the
part of `CLAUDE.md` that covers the module you change.

You cannot run the build or the tests here: there is no JDK and no Gradle. CI runs them. So write
the tests and the fragment with care; nobody will run them before CI does.

## 1. Changelog fragment (CI job `changelog`)

- A change to shipped code adds one NEW file `changelog.d/<type>-<slug>.md`. The rules are in
  `changelog.d/README.md`; read it before you write one.
- `<type>` is `added`, `changed`, `deprecated`, `removed`, `fixed`, `security`, `internal` or `none`.
  `<slug>` starts with a letter or digit; then letters, digits, `.`, `_`, `-`. Use the branch name.
- The six user-facing types start with front matter: `headline:` (required, one line, at most
  100 bytes, the outcome for an operator) and optional `refs: artyomsv/code-spire#N`. No other key.
  The body is Markdown bullets with no heading.
- An `internal` fragment has no front matter, only a body.
- Nothing an operator would notice: add `changelog.d/none-<slug>.md`.
- Never edit `CHANGELOG.md` or `spire-ui/src/changelog/releases.json`. The release writes them.
- No fragment is needed for `docs/`, `techdebt/`, `tools/`, `.github/`, `.claude/`, any `*.md`,
  tests, `spire-e2e/`, `spire-review-eval/`, `spire-arch/` (`UNCOUNTED` in `tools/changelog/changelog.mjs`).
- You may check the folder with `node tools/changelog/changelog.mjs validate`.

## 2. Tests

- Every change comes with tests. A bug fix comes with a test that fails without the fix.
- Find the existing tests of every class you change and update them when their expectation changes
  (for example `GateResourceTest` when a work-item gate response changes).
- Guard tests that a new change often breaks:
  - `WorkItemChangeCoverageTest`: a table that a work-item read starts to use needs a decision there
    (a change-feed trigger in a migration, or an `exempt` entry with its reason).
  - `ContractSchemaSnapshotTest`: a changed wire record changes `spire-contract/src/test/resources/contract-schema.txt`.
    Update that file in the same change. Add a field through a wither that lists every component.
  - The arch tests in `spire-arch` (`PureModulesAreFrameworkFreeTest`, `CoreIsProviderNeutralTest`
    and the others): no framework import in `spire-contract` or `spire-diff`, no provider name in core.
- A test fake of a saga port overrides every method the new path reaches.
- Dashboard (`spire-ui`): tests are vitest, `*.test.ts(x)` beside the file; CI also runs `tsc --noEmit`.

## 3. Issues, pull requests, commits

- Name an issue or pull request as `owner/repo#N` (`artyomsv/code-spire#123`), never a bare `#N`.
- Never put `close`, `closes`, `fix`, `fixes`, `resolve` or `resolves` before an issue number.
- Do not mention AI, an agent or a model as an author in commits or pull requests.

## 4. Paths you must not change

`.github/**`, `deploy/**`, `devops/**`, `**/security/**`. The factory refuses a build that touches them.

## 5. Docs travel with the change

- A behaviour change updates its docs in the same change: the doc under `docs/` that describes it,
  and `docs/UNVERIFIED.md` for anything not proven live. A doc under a protected path (`deploy/README.md`)
  is out of bounds: name it in the pull request instead.
- Never call this project "open source"; it is source-available.
- Commit subject: imperative, at most 72 characters.
