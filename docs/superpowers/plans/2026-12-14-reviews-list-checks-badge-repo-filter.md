# Reviews list: check counts, repository filter, no tiles

Approved by the operator on 2026-12-14. One pull request, after artyomsv/code-spire#544.

**Goal:** the Reviews list shows how far a head's checks are, can show one repository, and starts with the list.

## Decisions

- **Counts are stored, never read for the page.** Each read of a head's checks already counts them. `review_checks_wait`
  keeps the last counts (V140: `checks_done`, `checks_failed`, `checks_total`, all nullable). Reading the forge for
  each page was declined: it is slow and spends the forge's request limit.
- **The counts are the ones the wait uses:** the required checks when the forge marks any, else every check.
- **Waiting** shows `passed/total`, where passed is done minus failed. **Skipped** shows the failed count.
- **Unknown is no badge.** A skip from before V140, a check list that was cut short, or no checks: no number.
- **A skip keeps the numbers of the read that skipped it.** A CI re-run does not change them; a green one starts a new
  round, and a new round clears them.
- The forge read names at most 20 failed checks (`PullRequestLander.MAX_FAILED_CHECKS`). At that cap a skip shows
  `20+`, and a wait shows no badge, because its passed count is then unknown.
- A new count sends the list's change notice but does not move `updated_at`, so the row keeps its place.
- **Repository filter:** one repository or all, `?repo=github:acme/web`. It is a scope, like Show archived: the chip
  counts follow it. The server lists the repositories that have a review in the archive choice. The key is
  `provider:workspace/slug`, so two hosts of one forge type with the same path share an entry (a review's id does not
  tell them apart either).
- **Tiles:** removed with `todayFrom` and `ReviewPage.tiles`, which only they used.

## Review focus

1. A slow reader with an old pending count must not overwrite a skip's count.
2. A re-run on the same head must not show the earlier run's numbers.
3. A failed count write must not stop a review from starting or being skipped.
4. A repository in the address that has no rows (archived, or a typing error) must stay visible in the menu.
5. A page from a server without `repositories` (mid-upgrade) must still draw.

## Tasks

- [x] Counts: `CheckCounts`, `ChecksVerdict.counts`, V140, `ChecksProgress`, the resolver, `ReviewSummary.checks`
- [x] Server filter: `ReviewListQuery.repository`, `ReviewPage.repositories`; tiles and `todayFrom` out
- [x] UI: `checkCounts.ts`, the status icon's badge, the repository menu, tiles out
- [x] Docs: WIDGETS, DATA-MODEL, UNVERIFIED, HISTORY, CLAUDE.md, and the two notes left from artyomsv/code-spire#544
- [ ] CI green, then a live check on the dev stack
