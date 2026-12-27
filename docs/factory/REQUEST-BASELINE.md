# Factory request comparison

## What a scan pass costs since artyomsv/code-spire#638

Counted against a WireMock forge by `WorkScanCostTest.whatAPassCostsBeforeAndAfter`. The source has two list pages: eleven
tickets without a factory label, then one ticket with it. A read of one ticket is two issue reads and one timeline page.

| One pass | Before | Now |
|---|---:|---:|
| Every ticket is read or is new | 52 | 7 |
| Nothing changed since the last pass | 8 | 4 |

- **Before**, each list page and each ticket built its own client, and each client read the repository once. The test sends
  these requests again in the way the old scanner did: 2 × 2 for the pages and 12 × 4 for the tickets, or 1 × 4 when every
  idle item was skipped.
- **Now** each list page builds one client, and the tickets of that page use it: 2 × 2 for the pages and 3 for the ticket. The client
  checks that the repository's name still means the same project, so no page is listed without that check. A ticket is read when
  the list shows a mapped label, when the list does not state its labels, or when it has an item. A pass asks only for tickets
  that changed (`since`, `updated_after`, `updated >=`), and a full list is read every six hours. The time a pass asks from is the start
  of the last complete pass, less ten minutes. So a change is listed once more by the next pass when it happened after
  that time, however late the next pass starts. This holds for Jira too: its search takes a time without a
  zone, so the query is twelve hours wider, and the adapter leaves out the issues that did not change since the real time.
  A busy project costs more search pages there, not more ticket reads.
- Two of the 4 are the pass, a client and an empty list. The other two check the title of the one item (`WorkTitleRecheck`,
  artyomsv/code-spire#643): a client and one ticket read. With more items a pass that ended normally checks 3 tickets that it did not return, so
  such a pass costs 6 on GitHub, however many items there are, and one more when a ticket is refused, because the list is asked then. The first pass after a
  start checks none. These reads are part of the budget below. The scan leaves room for one round, and a round that did not fit goes first in the next window, or five minutes after the last round.
- An item that a failed tracker read stopped is read again on each pass until a read answers: three requests, or one when
  its ticket cannot be read. The good read then moves the item on, which also reads its specification and plan when they are tickets. An item whose
  ticket is gone costs its one request on every pass.
- A source sends at most about 100 scan requests in five minutes, 5 of them (6 for Jira) kept for the title checks, and the scan stops while the account is under the low mark of the
  bell (`spire.forge-api-usage.low-percent`). It goes on at the same ticket.

`WorkItemIntakeIT.requestBaseline` checks the same per caller: discovery 8 requests (its labelled ticket has two timeline
pages), an unchanged cycle 4, or 2 when something else read the ticket after the last title check, because a good read counts as
that check. The rest of this page is the comparison of 2026-12-21, before this change. Its fixture notes and
its rules for idle items describe the pinned revisions, where a ticket without a label still got a `not_eligible` item.

**Live comparison pending.** No account window was measured with this version.

## What the pull request watch costs (artyomsv/code-spire#754)

**Not measured:** these numbers come from reading the code. The watch (`WorkPullRequestWatch`) reads the pull request of delivered items at
deliver, review or land, at most 20 every 2 minutes, unless a land in progress reads it already. It did this before artyomsv/code-spire#754 too.

| Step | GitHub requests | When |
|---|---:|---|
| Read one pull request with its checks | at least 3 | each pass, for each item in the batch. More when the checks need more than one page |
| The commit of the base branch now | 1 | with the read, when the pull request conflicts or is behind |
| Notice that a stuck item can go on | 0 | it uses the read above |
| Compare the changed files | at most 3 for each older base commit that was merged | once for each head and base commit of now; a read that failed is asked again after 15 minutes |
| Read the ticket before a try starts | about 4 | when a try can start. When it then cannot, again after 15 minutes: about 16 an hour for such an item and each orchestrator |
| Read the merge methods of the repository | 1 | only before a land gate that opens because the land is clear |
| Read the pull request again | at least 3, and the base commit | just before the locks of a try |

One waiting item therefore costs at least 90 requests an hour, or 120 with a conflict. With more than 20 such items each one is read less often, every `ceil(N/20) x 2` minutes, so a full batch costs at
least 1800 requests an hour. The watch has no budget and does not look at the low mark of the bell.

## Pull request summary

Idle ineligible items no longer occupy tracker comment slots. GitHub already bypasses
that poller. The separate scanner change targets repeated issue and timeline reads
when complete list labels and the stored decision rule out admission. Discovery,
possible matches and signed events still require authoritative evidence.

**Controlled comparison pending.** The wrapper stopped before compilation because
Java was unavailable. Docker was also absent. No journals were produced and the
counter, recovery and admission suites remain unverified. The scanner change preceded
baseline attribution. Confirm the repeating caller before rollout and revisit the
change if the evidence disagrees. **Live comparison pending.** Neither operator
window has been supplied. No account savings have been established.

## Reproduce

Use JDK 25, Docker for Quarkus Dev Services, Node 22 and two clean checkouts.
The before harness at `9dd7ebda022421645d56c0d7e45468a1358274a9` preserves production
revision `ebfd33042076b31c55b1d5c78f5c625f6d865338`. The finished implementation is
`9b4a6609081c2111c1a9a376542b322194a12ada`. Its trace separates setup and adds assertions without
changing the fixtures or schedule. Run this Bash block from the reporting revision,
setting BEFORE and AFTER to the absolute checkout directories at those commits.
Use a fresh test database for each run. The test profile disables scheduled work
scans, activity, effects and outbox jobs. Keep build logs and full XML local.

```bash
set -euo pipefail
results=$(mktemp -d)
capture() (
  cd "$1"
  test "$(git rev-parse HEAD)" = "$(git rev-parse "$3^{commit}")"
  git diff --quiet HEAD
  for run in 1 2; do
    ./gradlew :spire-orchestrator:test \
      --tests dev.codespire.orchestrator.work.WorkItemIntakeIT.requestBaseline \
      --rerun-tasks >"$results/$2-$run.log" 2>&1
    grep -oE 'TEST_(HTTP|PORT|SWEEPS) [A-Za-z0-9 |_-]+' \
      spire-orchestrator/build/test-results/test/TEST-dev.codespire.orchestrator.work.WorkItemIntakeIT.xml \
      >"$results/$2-$run"
  done
)
capture "$BEFORE" before 9dd7ebda
capture "$AFTER" after 9b4a6609
node tools/factory/compare.mjs "$results"/{before,after}-{1,2} >"$results/comparison.md"
cat "$results/comparison.md"
```

Publish only the categorized tables. The comparator requires every caller and fixture,
including zero rows, checks row totals and rejects disagreement within either pair.
Each cell reports before → after (after minus before) for **one** complete window.
Repeats check reproducibility and do not double the sample. Run
`node --test tools/factory/compare.test.mjs` to check the comparator with synthetic data.

## Measurement window

Each run covers these calls in order. The window is defined by completed operations.
The test uses the real GitHub adapter and a private WireMock server.

- Setup includes source registration and actor lookup. Discovery starts empty.
  Page one contains eleven unlabelled items, TEST-I1 through TEST-I11, to cross the
  ten-item reconciliation bound. Page two contains TEST-A, with the authorized label
  event on its second timeline page.
- A separate resume starts TEST-A's specification attempt using a test phase capability.
  The test checks for one active item and eleven idle `not_eligible` items.
- Two unchanged cycles use the same responses. Each cycle, including discovery, calls
  `WorkSourceScanner.scan` until both the batch and cursor clear and checks for leftover
  candidates. TEST_SWEEPS reports actual invocations per cycle.
- Two GitHub activity drains precede two drains with a polling-capable test port on the
  same rows. TEST_PORT reports client creations per drain and activity pages per item.
  The control returns empty comment pages and fails on issue or timeline access.
  Keep these port counts separate from HTTP totals.
- Two signed label deliveries each go through `WorkItemIntake.accept` twice, once
  for delivery and once for identical redelivery. TEST-A still has the label.
  TEST-I1 receives a stale hint while its authoritative labels remain empty.
- A separate transition observation rechecks TEST-A. A phase comment dispatch through
  `WorkSourceEffects` and replay of the same effect end the window.

List and timeline requests use `per_page=100` with explicit next links. Hold the
three complete scan cycles fixed. Record actual scanner invocations separately because
a fully filtered first page can advance without an extra reconciliation sweep.

## Controlled results

| One complete window | Before | After | Change |
|---|---:|---:|---:|
| Issue GET | pending | pending | pending |
| Timeline GET (both pages) | pending | pending | pending |
| Shared list GET | pending | pending | pending |
| Polling control clients | pending | pending | pending |
| Polling control activity pages | pending | pending | pending |

Attach the generated breakdown here after both pairs agree. Sum both timeline columns
in the All row. Sum control clients and activity pages separately over both drains.
Every caller window checks categorized HTTP counts against the entire WireMock journal
and rejects unmatched requests before resetting it.

### How to interpret the rows

- **Setup and shared requests.** Registration and actor lookup contribute metadata.
  Fetching each list page still builds a client. Retained candidates also need clients
  for verification. Repository checks during setup or client creation belong to
  TEST-shared within their caller window. Do not allocate these or list pages to items.
- **Discovery and unchanged scans.** Compare each TEST-I1 through TEST-I11 on both
  unchanged cycles. A skipped candidate avoids client creation for reconciliation,
  both issue reads and the label audit. Discovery has no prior decision to reuse.
  TEST-A remains active and needs the second timeline page to establish who applied
  the label. Missing evidence, changed identity or authority, outstanding work and
  even previously denied mapped labels still require checks.
- **Activity.** GitHub skips client creation on both revisions. The polling-capable
  control isolates the change in client construction and activity pages for idle
  items while TEST-A must still be polled. Its port calls never count as GitHub HTTP.
- **Delivery and other workflows.** Compare each first delivery to its own replay.
  Intake must check current identity, labels, actor and policy even for a stale hint.
  Delivery receipts allow duplicate suppression. Resume and transition observation
  have separate windows for their own checks. The comment effect looks for an existing
  marker before writing. Its replay tests whether dispatch repeats any work.

## Regression and admission checks

Run the focused Gradle command above separately at `827da464` and confirm it fails
on the first unchanged idle count with the old scanner. A setup failure proves nothing.
On the finished revision the assertions require two issue reads and one timeline page
per idle item at discovery and zero on each unchanged cycle. Each cycle must fetch both
list pages once, read TEST-A twice and fetch both active timeline pages. These are
assertions awaiting execution.

Run the affected suites from the finished checkout after collecting the journals.

```bash
./gradlew :spire-worksource:test :spire-worksource-github:test \
  :spire-orchestrator:test --tests 'dev.codespire.orchestrator.work.*' --rerun-tasks
```

Check the results for WorkActivityPollerIT, WorkItemIntakeIT, WorkSourceScannerTest,
WorkSourceScanWarningTest, WorkSourceProcessRecoveryIT and GitHubIdleAdmissionIT.
The admission controls exercise signed delivery and recovery on a later list page
independently, including replay, denied or missing actors, stale labels, identity
mismatch and policy removal.

## Live account comparison

Capture the before window **before rollout**. Repeat after all instances have upgraded.
Use the same bot account and comparable complete UTC windows, preferably 24 hours each,
aligned to reporting buckets. Allow usage reports to arrive before querying. Record
idle and active counts, scan and activity cadence, and any differences in discovery,
deliveries, retries or other workflows sharing the account.

| Window | Version | UTC start inclusive | UTC end exclusive | Idle / active | Scan / activity cadence | GET `/repos/{}/{}/issues/{}` | GET `/repos/{}/{}/issues/{}/timeline` |
|---|---|---|---|---|---|---:|---:|
| Before | pending | pending | pending | pending | pending | pending | pending |
| After | pending | pending | pending | pending | pending | pending | pending |
| After minus before | — | — | — | — | — | pending | pending |

Run this read-only query once per window with psql variables `bot_source`, `start_utc`
and `end_utc`. Use the account's recorded source and explicit UTC timestamps.

```sql
SELECT path_template, SUM(calls) AS calls
FROM orchestrator.forge_api_usage
WHERE source = :'bot_source'
  AND method = 'GET'
  AND window_start >= :'start_utc'::timestamptz
  AND window_start < :'end_utc'::timestamptz
  AND path_template IN ('/repos/{}/{}/issues/{}', '/repos/{}/{}/issues/{}/timeline')
GROUP BY path_template
ORDER BY path_template;
```

This includes all instances and status classes. Investigate missing rows or gaps in
reporting before recording a zero. The account totals cannot identify individual
items or callers. The original estimates lack comparable windows and cannot fill
the table. Keep credentials, raw paths and ticket data out of the report.
