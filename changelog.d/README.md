# Changelog fragments

Every pull request that changes shipped code adds **one new file in this directory**: what changed,
from an operator's point of view. At release time the `release-pr` workflow collects the files into a
new version section of `CHANGELOG.md` and into `spire-ui/src/changelog/releases.json` (the dashboard's
"What's new" dialog and changelog page), and deletes them.

Do not edit `CHANGELOG.md` or `releases.json` by hand: the release writes them.

One file per change, rather than one shared file, because two pull requests that add two different
files never conflict.

## Naming

```
changelog.d/<type>-<slug>.md
```

| Type | Use it for | Shown in the dashboard |
|---|---|---|
| `added` | a new capability | yes |
| `changed` | different behaviour of something that existed | yes |
| `deprecated` | something that will go away | yes, under Changed |
| `removed` | something that went away | yes, under Changed |
| `fixed` | a defect an operator could meet | yes |
| `security` | a security fix or hardening, a dependency update for a CVE | yes |
| `internal` | a change no operator sees: refactoring, CI, tests | no, `CHANGELOG.md` only |
| `none` | nothing to say | nowhere |

`<slug>` starts with a letter or digit, then letters, digits, `.`, `_` or `-`. The branch name is the
easy unique choice.

## Format

A user-facing fragment (the first six types) starts with front matter:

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
| `headline` | Required. One line, at most 100 bytes. The outcome for an operator, not the mechanism. The dashboard shows only this line |
| `refs` | Optional. Comma-separated, each `owner/repo#N`. A bare `#N` is refused. Never a closing keyword |

Any other key is refused. The body (optional on these types) is Markdown bullets for `CHANGELOG.md`,
with no heading: the release writes every heading.

An `internal` fragment has no front matter, only a body. A `none` fragment may hold anything, and
produces nothing.

Anything in this directory that is neither this README nor a valid fragment is refused: a symlink, an
empty file, a stray file, a subdirectory.

Write for the operator who upgrades: no internal code names, no product working name, never "open
source".

## Writing one

By hand from the example above, or:

```bash
node tools/changelog/changelog.mjs new fixed my-branch --headline "…" --refs artyomsv/code-spire#123
```

## The check

The CI job `changelog` validates every fragment and, on a pull request, refuses a diff that changes a
counted file without ADDING a fragment. Changes that need none: `docs/`, `techdebt/`, `tools/`,
`.github/`, `.claude/`, any `*.md`, tests (`src/test/`, `spire-ui/src/**/*.test.*`), `spire-e2e/`,
`spire-review-eval/`, `spire-arch/`. The list is `UNCOUNTED` in `tools/changelog/changelog.mjs`.

Dependabot pull requests skip the gate: a dependency update reaches a release only when a person adds
a `security-*` fragment for it.
