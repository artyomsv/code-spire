# Big Pull Request Diffs on GitHub Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A GitHub pull request that GitHub will not diff in one call (over 300 files) is read in pages of 100 files and reviewed, up to a file limit that defaults to 500 and is set in Settings → General.

**Architecture:** `GitHubDiffSource.fetchDiff` keeps the one-call diff; on GitHub's size refusal (HTTP 406, already exposed as `ScmApiException.isDiffTooLarge()`) a new `GitHubPullRequestFiles` reads `GET /pulls/{n}/files` page by page, writes unified diff text the way `GitLabDiffSource.synthesizeUnifiedDiff` does, and parses it with `UnifiedDiffParser`. The limit is the existing `caps.max-changed-files` cap, which gets a default of 500; the existing gate in `ResultSaga.diffSizeDecision` refuses above it.

**Tech Stack:** Java 25, Quarkus, WireMock (adapter tests), React + vitest (settings field).

**Spec:** `docs/superpowers/specs/2026-12-14-big-pr-diff-design.md`

## Global Constraints

- **No builds or tests on the host** (`~/.claude/rules/no-local-builds.md`). Every "verify" step is: commit, push, read the pull request's CI. One pull request for the whole plan; open it (not a draft) with the first push.
- A pull request of 300 files or fewer must make the same single call as today and no `/files` call.
- Page size 100. At most 30 pages (3,000 files, GitHub's own ceiling).
- Default file limit 500. The setting accepts 1 to 3,000.
- A file GitHub returns without a patch but with changed lines must be `tooLarge` and the `Diff` must be `truncated`. A file with no patch and no changed lines (pure rename, binary, mode change) must not mark the diff truncated.
- No new user-visible occurrence of the product's working name.
- Commit messages: imperative, 72 characters on the first line, no closing keywords, issue references as `owner/repo#N`, no authoring trailers.
- Mutation-check each new guard before the last review round (break the line, read exactly one red test in CI or by reasoning recorded in the pull request).

## Review Focus

1. A pure rename of 305 files (the pull request that started this): every entry has no `patch` and `changes: 0`. Expect 305 `RENAMED` files, `truncated` false, and a review that may approve. Test in Task 1.
2. A pull request over 3,000 files: `/files` silently stops at 3,000. Expect the terminal too-large failure, not a review of the first 3,000. Test in Task 1.
3. A patch whose last line has no newline, and a path with a space: the written diff text must still parse into the right file. Test in Task 1.
4. A stored limit above 3,000 from before this change: expect it to read as stored (it only refuses less), and the settings screen to show it; the server rejects a new save above 3,000. Test in Task 2.
5. The one-call diff refused for line count, not file count (GitHub answers 406 for a diff over 20,000 lines too): expect the same paged read. Covered by Task 1's refusal test, which keys on the status only; say so in the test name.

---

### Task 1: Paged diff read in the GitHub adapter

**Files:**
- Create: `spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubPullRequestFiles.java`
- Modify: `spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubDiffSource.java:88-105` (`fetchDiff`, `fetchCompareDiff`)
- Test: `spire-scm-github/src/test/java/dev/codespire/scm/github/GitHubPagedDiffTest.java` (WireMock, set up like `GitHubApiTest`)

**Interfaces:**
- Consumes: `GitHubClient.getJson(String)`, `GitHubClient.getDiff(String)`, `GitHubApiException.isDiffTooLarge()`, `UnifiedDiffParser.parse(String)`, `FilePatch`, `Diff`.
- Produces: `final class GitHubPullRequestFiles` with `GitHubPullRequestFiles(GitHubClient client)` and `Diff read(RepoRef repo, long prId, String commit)`; constants `static final int PAGE_SIZE = 100`, `static final int MAX_PAGES = 30`.

- [ ] **Step 1: Write the failing tests** in `GitHubPagedDiffTest`. Stub `GET /repos/acme/widgets/pulls/42` with `Accept: application/vnd.github.diff` → 406 unless a test says otherwise. Entries are JSON objects with `filename`, `previous_filename`, `status`, `changes`, `patch`.

```java
@Test void aRefusedDiffIsReadInPagesOfOneHundred()            // pages of 100, 100, 5 → diff.files().size() == 305;
                                                              // verify ?per_page=100&page=1..3 requested, page=4 never
@Test void aDiffGitHubCanGenerateMakesNoFilesCall()           // 200 diff → verify(0, getRequestedFor(urlPathEqualTo(".../pulls/42/files")))
@Test void aLineCountRefusalIsReadInPagesToo()                // same 406, one page of 2 → 2 files (Review Focus 5)
@Test void aPureRenameHasNoHunksAndDoesNotTruncate()          // status "renamed", changes 0, no patch →
                                                              // change()==RENAMED, oldPath/newPath set, !diff.truncated()
@Test void aFileWithChangesButNoPatchIsTooLargeAndTruncates() // changes 4200, no patch → tooLarge()==true, diff.truncated()
@Test void anAddedADeletedAndAModifiedFileKeepTheirKind()     // "added"→ADDED, "removed"→DELETED, "modified"→MODIFIED, hunks read
@Test void aPatchWithNoFinalNewlineAndAPathWithASpaceParse()  // newPath "docs/read me.md", patch not ending in \n,
                                                              // next entry still its own file (Review Focus 3)
@Test void aBinaryFileWithNoChangesDoesNotTruncate()          // status "modified", changes 0, no patch → !diff.truncated()
@Test void morePagesThanGitHubServesIsTooLarge()              // PR JSON "changed_files": 3001 →
                                                              // GitHubApiException with isDiffTooLarge(), no /files call
@Test void aRefusedCompareIsNoCompare()                       // GET /compare/a...b diff → 406 → fetchCompareDiff returns null
@Test void aCompareThatFailsOtherwiseStillThrows()            // 500 → GitHubApiException (status 500)
```

- [ ] **Step 2: Implement `GitHubPullRequestFiles.read`.**
  - First `client.getJson(prPath)`; when `changed_files > PAGE_SIZE * MAX_PAGES` throw `new GitHubApiException(406, "GET", path, "the pull request changes more than 3000 files")`.
  - Loop `page = 1..MAX_PAGES`: `client.getJson(prPath + "/files?per_page=100&page=" + page)`; stop after a page with fewer than 100 entries (the `GitHubCiReads` paging style; no `Link` header).
  - For each entry append `diff --git a/<old> b/<new>` (old = `previous_filename` or `filename`), then `new file mode 100644` / `deleted file mode 100644` / `rename from`+`rename to` by `status` (`added`, `removed`, `renamed`; `copied` as `copy from`/`copy to`), then `patch` with a final newline added when missing. Same shape as `GitLabDiffSource.synthesizeUnifiedDiff` (`spire-scm-gitlab/.../GitLabDiffSource.java:181`); read `UnifiedDiffParser` first for the header lines it recognises and how it reads a quoted path.
  - After parsing, for each path whose entry had no `patch` and `changes > 0`, replace its `FilePatch` with the same record and `tooLarge = true`. `Diff.truncated` is true when any such file exists.

- [ ] **Step 3: Wire it in `GitHubDiffSource`.**

```java
@Override
public Diff fetchDiff(RepoRef repo, long prId, String commit) {
    try {
        return new Diff(commit, UnifiedDiffParser.parse(client.getDiff(prPath(repo, prId))), false);
    } catch (GitHubApiException e) {
        if (!e.isDiffTooLarge()) {
            throw e;
        }
        return new GitHubPullRequestFiles(client).read(repo, prId, commit);
    }
}
```

  `fetchCompareDiff`: catch `GitHubApiException`, return `null` when `isDiffTooLarge()`, rethrow otherwise. `null` is the port's "cannot compare" (`ReconcileSteps.compareOrNull` then uses the whole diff). Update both Javadocs and the class Javadoc with the 300-file limit.

- [ ] **Step 4: Check the callers of a null compare.** Grep `fetchCompareDiff(` in `spire-review-worker/src/main`; each caller other than `ReconcileSteps.compareOrNull` (for example in `HarnessScope`, `DeltaPatches`) must already accept `null` because GitLab returns it. If one does not, guard it there and add a test beside its existing tests.

- [ ] **Step 5: Check the retry wrapper.** In `spire-review-worker/.../adapters/RetryingDiffSource.java`, confirm `isWorthRetrying` is false for a 406; if an existing test does not pin that, add `aDiffTooLargeAnswerIsNotRetried` to its test class.

- [ ] **Step 6: Commit and push; open the pull request.**

```bash
git add spire-scm-github spire-review-worker docs/superpowers
git commit -m "Read a GitHub diff in pages when one call is refused"
git push -u origin fix/big-pr-diff
```

Expected in CI: the `spire-scm-github` tests green, `GitHubPagedDiffTest` 11 passed.

---

### Task 2: A default of 500 for the file limit

**Files:**
- Modify: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/caps/CapPolicy.java` (`maxChangedFiles`, class Javadoc)
- Modify: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/settings/CapSettingsResource.java:53` (upper bound)
- Test: `spire-orchestrator/src/test/java/dev/codespire/orchestrator/caps/CapPolicyTest.java`, `.../pipeline/DiffSizeGateTest.java`, `.../settings/CapSettingsResourceTest.java`

**Interfaces:**
- Produces: `public static final int DEFAULT_MAX_CHANGED_FILES = 500;` and `public static final int MAX_CHANGED_FILES_CEILING = 3000;` on `CapPolicy`. `maxChangedFiles()` keeps its `OptionalInt` return type and is now always present.

- [ ] **Step 1: Change and add tests.**

```java
// CapPolicyTest — replace the "unset is unlimited" assertion for this key only
assertEquals(500, policy.maxChangedFiles().orElseThrow(), "an unset file limit is the default");
@Test void aZeroOrUnparseableFileLimitIsTheDefault()   // "0", "-3", "many" → 500
@Test void aStoredFileLimitAboveTheCeilingIsKept()     // "5000" → 5000 (Review Focus 4)
// the other four keys keep "unset is unlimited"; assert maxDiffBytes().isEmpty() in the same test

// DiffSizeGateTest — with the real CapPolicy and nothing stored
@Test void fiveHundredFilesPassAndFiveHundredOneAreRefusedByDefault()

// CapSettingsResourceTest
@Test void aFileLimitAboveThreeThousandIsRejected()    // PUT maxChangedFiles 3001 → 400, body names maxChangedFiles and 3000
@Test void anUnsetFileLimitReadsAsFiveHundred()        // GET → maxChangedFiles 500
```

  Every saga test fake that overrides `maxChangedFiles()` keeps its own value; do not touch them.

- [ ] **Step 2: Implement.** `maxChangedFiles()` returns `OptionalInt.of(readInt(KEY_MAX_CHANGED_FILES).orElse(DEFAULT_MAX_CHANGED_FILES))`. Rewrite the class Javadoc's "unset means unlimited" paragraph: it holds for the other caps; the file limit has a default because GitHub's paged read needs a bound and an unbounded one costs 30 calls per refused pull request. In `CapSettingsResource.set` add a `maxChangedFiles` bound of `MAX_CHANGED_FILES_CEILING` with its own message ("maxChangedFiles must be at most 3000, the most files GitHub serves for one pull request"); do not reuse `requireAtMost`, whose message speaks of a year.

- [ ] **Step 3: Commit and push.**

```bash
git commit -am "Default the changed-files limit to 500"
git push
```

Expected in CI: `spire-orchestrator` tests green.

---

### Task 3: The settings field

**Files:**
- Modify: `spire-ui/src/components/CapSettings.tsx:90-104`
- Test: `spire-ui/src/components/SettingsGeneral.caps.test.tsx`

- [ ] **Step 1: Tests.** Assert the hint text `Refuse a diff that touches more files than this. Blank means the default, 500. At most 3,000.`, the input's `placeholder` `500` and `max` `3000`. Check the file's existing "clear the field" case still sends `maxChangedFiles: null`.

- [ ] **Step 2: Implement** the hint, `placeholder="500"`, `max={3000}` on the one input. No other field changes.

- [ ] **Step 3: Commit and push.** `git commit -am "Show the changed-files default in settings" && git push`. Expected in CI: the UI test job green.

---

### Task 4: Documents

**Files:**
- Modify: `CLAUDE.md` (Status: rewrite the "Review input limit" bullet to add the paged read and the default; do not append a new history entry there)
- Modify: `docs/HISTORY.md` (append the milestone; under Upgrading: an empty "Max changed files" is now 500 on every forge, raise it before upgrading if larger reviews are wanted)
- Modify: `docs/UNVERIFIED.md` (new entry: the paged read, the no-patch rule and the 3,000 refusal are proven against WireMock only; the 406 status for a file-count refusal is the adapter's existing assumption and was not re-measured)
- Modify: `docs/SCM-MAPPING.md` (GitHub: one-call diff limit, `/files` paging, 3,000 ceiling, compare has no paged form)
- Modify: `docs/superpowers/specs/2026-12-14-big-pr-diff-design.md` (paging is by `page` number, not the `Link` header; the no-patch rule's two cases)

- [ ] **Step 1: Write them.** Plain statements, dates as 2026-12-14, issue references in full form.
- [ ] **Step 2: Commit and push.** `git commit -am "Document the paged GitHub diff and the file limit default" && git push`.
- [ ] **Step 3: Request review.** `node "$HOME/.claude/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>` (run from dotai's real path, per the memory note). Wait for CI: `gh pr checks <n> --watch`. On red: `gh run view <run-id> --log-failed`, fix, push.

---

## After merge (operator)

Release, deploy to `spired.dev`, press Re-run on `stukans/monorepo#1997`. A posted review is the success check; then move the UNVERIFIED entry's main path to live-proven in the next pull request.
