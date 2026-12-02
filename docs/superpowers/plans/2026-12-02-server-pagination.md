# Pages Cut by the Server — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Reviews, Runs and Work items read one page of 50 rows at a time from the server, with live updates, search and
filter counts that still cover every row.

**Architecture:** One paging contract (`offset`, `limit` → `{items, total, offset, limit, counts}`) on the three list
endpoints. The reviews socket stops sending rows and sends `{"changed":[ids]}` notices, batched for 250 ms, like
Work items. The runs socket keeps its row frames for the run page but drops its snapshot; the runs list treats a frame
as a notice. The UI gets one `Pager` and one URL-state hook, and re-reads its page through `noticeLive`.

**Tech Stack:** Java 25, Quarkus 3.38.3 (REST, websockets-next), Postgres, Flyway; React, React Query, react-router
(`HashRouter`), vitest.

**Spec:** `docs/superpowers/specs/2026-12-02-server-pagination-design.md`

## Global Constraints

- **No build, test or lint runs on this host.** Every "Run" step below means: push the branch and read the CI job
  (`gh pr checks <n>`, `gh run view <id> --log-failed`). A task's tests are "watched failing" by reading the red CI run
  of the commit that adds them, when practical; otherwise the commit is test+code together and the CI result is the
  evidence. Never report a result you did not read in CI.
- Page size 50 by default, at most 200. `offset` ≥ 0. A bad value (negative, zero limit, above 200, not a number) is
  a **400** with a sentence, never a clamp and never a 404. Take numbers as `String` and parse them (RunResource's
  `pageSize` shows why: an `int` param answers 404 on `abc`).
- Response shape: `{items, total, offset, limit, counts}`. `total` follows filter and search; `counts` covers every row
  in scope (archived rows only when `includeArchived`), not the filter or the search.
- Order: reviews `updated_at DESC, review_id DESC`; runs `started_at DESC, run_id DESC`; work items unchanged.
- Search `q`: case-insensitive substring, plain text: `\`, `%` and `_` are escaped (`ESCAPE '\'`). At most 200
  characters, else 400.
- Notices: `{"changed":[sorted ids]}`, one frame per 250 ms window, nothing on open. Roles `spire-viewer`, `spire-admin`.
- UI: filter, search and page live in the URL (`?filter=&q=&page=&archived=1`); page is 1-based in the URL. A new
  filter or search drops `page`. A page past the end replaces itself with the last page. Rows stay on screen during a
  re-read (`placeholderData: keepPreviousData`). Search waits 300 ms after the last key.
- Copy: "Previous page", "Next page", "51–100 of 240", "0 items". No new user-visible "Code Spire". No emoji.
- Test data: `TEST-` / `CANARY-` labels only. Commits: imperative, ≤72 chars, body when not trivial, no AI attribution,
  no closing keyword before an issue number. CRLF tree: edit with scripts that keep CRLF.
- 4-space Java indent, explicit types over `var`; 2-space TS, `interface` for object shapes.

## Review Focus

1. **A review not on the open page changes.** The review page and its `HarnessRunLink` must still re-read: they now
   listen for their own id in the notice, not for a changed row in a full list (Task 6 test).
2. **The reviews socket drops and comes back.** The open re-reads every review query, because notices sent while it
   was down are lost (Task 6 test; Task 3 asserts nothing is sent on open).
3. **The last row of the last page is archived or filtered away.** The page is now past the end and must move to the
   new last page, not show "0 items" with a total above 0 (Task 5 test).
4. **Search text with `%`, `_` or `\`.** It must match those characters literally (Task 2 test).
5. **A run page open while the runs socket reconnects.** No snapshot arrives any more, so the run page must re-read on
   open or it keeps a stale status (Task 7 test).

## File Structure

Server (`spire-orchestrator/src/main/java/dev/codespire/orchestrator/`):
- Create `web/PageParams.java`: parse and check `offset`/`limit`.
- Create `web/ListPage.java`: the response record.
- Create `web/LikePattern.java`: escape a search text for `ILIKE`.
- Create `readmodel/ReviewChip.java`: the status-to-chip rule, in Java and as one SQL expression.
- Create `readmodel/ReviewListQuery.java`, `readmodel/ReviewPage.java`: the query and its answer (tiles included).
- Create `ws/ReviewChangeNotices.java`: the 250 ms batcher for review ids.
- Modify `readmodel/ReviewProjection.java`, `web/ReviewsResource.java`, `ws/ReviewsSocket.java`,
  `work/WorkItemResource.java`, `factory/RunResource.java`, `factory/FactoryRunProjection.java`, `ws/RunsSocket.java`.
- Create `src/main/resources/db/migration/V125__list_page_order.sql`.

UI (`spire-ui/src/`):
- Create `components/Pager.tsx`, `hooks/useListParams.ts`, `useReviewChanges.ts`.
- Modify `api.ts`, `App.tsx`, `components/ReviewsList.tsx`, `components/ReviewsFilters.tsx`, `components/ReviewDetail.tsx`,
  `components/HarnessRunLink.tsx`, `components/PromptSamplePicker.tsx`, `components/Runs.tsx`, `useLiveRuns.ts`,
  `hooks/useRunDetail.ts`, `components/work-items/WorkItems.tsx`, `index.css`.
- Delete `useLiveReviews.ts` and `useLiveReviews.test.tsx`.

---

### Task 1: The paging contract

**Files:**
- Create: `web/PageParams.java`, `web/ListPage.java`, `web/LikePattern.java`
- Modify: `work/WorkItemResource.java` (list: lines ~129, ~159–186)
- Test: `src/test/java/dev/codespire/orchestrator/web/PageParamsTest.java`, `web/LikePatternTest.java`,
  `work/WorkItemIntakeIT.java`

**Interfaces:**
- Produces:
  - `record PageParams(int offset, int limit)` with `static PageParams parse(String offset, String limit)`;
    constants `DEFAULT_LIMIT = 50`, `MAX_LIMIT = 200`. Null or blank means the default. Throws
    `BadRequestException` with entity `"Use a whole offset of 0 or more and a limit from 1 to 200"`.
  - `record ListPage<T>(List<T> items, long total, int offset, int limit, Map<String, Long> counts)`.
  - `final class LikePattern { static String contains(String text); static final int MAX_LENGTH = 200; }` returns
    `%escaped%` with `\`, `%`, `_` prefixed by `\`; throws `BadRequestException` above 200 characters.

- [ ] **Step 1: Write the failing tests**

`PageParamsTest`: `defaultsTo0And50` (`parse(null, null)` → `(0, 50)`; `parse("", " ")` → `(0, 50)`);
`acceptsTheEdges` (`("0","1")`, `("10","200")`); `refuses` parameterised over `("-1","50")`, `("0","0")`,
`("0","201")`, `("abc","50")`, `("0","1.5")` → `BadRequestException` with status 400 and the sentence above.
`LikePatternTest`: `"50%_off\\x"` → `"%50\\%\\_off\\\\x%"`; plain `"abc"` → `"%abc%"`; 201 chars → 400.
`WorkItemIntakeIT`: change the call to the new signature (`list("0", "100", ...)`) and add
`aLimitAbove200IsRefused` (`list("0","201",null)` → `BadRequestException`).

- [ ] **Step 2: Implement** `PageParams`, `ListPage`, `LikePattern`. Change `WorkItemResource.list` to take
  `String offset, String limit`, use `PageParams.parse`, and return `ListPage<View>`; delete its own `Page` record and
  its `"1–100"` check. The JSON shape is unchanged, so the Work items UI needs no change for this task.

- [ ] **Step 3: Commit, push, read CI** — `git commit -m "Add one paging rule for list endpoints"`.
  Expected: `PageParamsTest`, `LikePatternTest`, `WorkItemIntakeIT` green.

### Task 2: One chip rule and a paged review query

**Files:**
- Create: `readmodel/ReviewChip.java`, `readmodel/ReviewListQuery.java`, `readmodel/ReviewPage.java`,
  `db/migration/V125__list_page_order.sql`
- Modify: `readmodel/ReviewProjection.java` (`listSummaries`, line ~1597)
- Test: `readmodel/ReviewChipTest.java`, `readmodel/ReviewListPageIT.java`; update every test that calls
  `listSummaries` (`ReviewProjectionTest`, `ReviewListSeverityCountsIT`, `ReviewListVendorBadgeTest`,
  `SeatCostProjectionIT`, `PurgedChargeIsolationIT`, `ReviewProjectionPriorRunIT`,
  `ReviewProjectionConversationFindingTest`, `ReviewArchivalTest`)

**Interfaces:**
- Consumes: `PageParams`, `LikePattern` (Task 1).
- Produces:
  - `enum ReviewChip { REVIEWING("reviewing"), COMPLETED("completed"), NEEDS_ATTENTION("failed"), CLOSED("closed") }`
    — the string is the wire id the UI already uses. `static ReviewChip of(String status, boolean degraded)`;
    `static Optional<ReviewChip> byId(String id)` (`"all"` and null mean no chip); `static final String SQL` — one
    `CASE` over `rs.status` and `rs.degraded` giving the wire id; `static final Set<String> KNOWN_STATUSES`.
  - `record ReviewListQuery(PageParams page, Optional<ReviewChip> chip, String q, boolean includeArchived, Instant todayFrom)`.
  - `record ReviewTiles(long inFlight, long completedToday, long needsAttention)`.
  - `record ReviewPage(List<ReviewSummary> items, long total, int offset, int limit, Map<String, Long> counts, ReviewTiles tiles)`.
  - `ReviewPage ReviewProjection.listPage(ReviewListQuery query)`.

The chip rule (copied from `ReviewsFilters.tsx` `matchesChip`, plus one ruling):

| Chip | Statuses |
|---|---|
| reviewing | `reviewing`, `waiting_for_checks` |
| completed | `completed` and not degraded |
| failed (Needs attention) | `failed`, `refused`, `completed` and degraded, **and any status not listed** |
| closed | `cancelled`, `superseded`, `skipped`, `observed` |

`observed` is in no chip today (only All). It goes to Closed: an observed pull request asks nothing of anyone. An
unknown status goes to Needs attention, so a new status is seen, never hidden (CLAUDE.md gotcha on statuses).

Tiles: `inFlight` = status `reviewing`; `completedToday` = chip `completed` and `updated_at >= todayFrom`;
`needsAttention` = chip `failed`. Tiles and `counts` cover the same scope: live rows, plus archived ones when
`includeArchived`; never the chip or the search.

Search `q` matches, case-insensitive, any of: `slug`, `pr_id::text`, `author`, `commit_sha`, `title`, `source_branch`
(the six fields `ReviewsList.tsx` matches today; `repo` is `slug`).

- [ ] **Step 1: Write the failing tests**

`ReviewChipTest`:
- `everyKnownStatusIsInExactlyOneChip`: for each status in `KNOWN_STATUSES` and each `degraded` value, `of(...)` is
  defined, and the list of known statuses equals the `ReviewStatus` union in `spire-ui/src/api.ts` (read the file
  with `Files.readString`, extract the quoted members between `export type ReviewStatus =` and the next `;`), so a
  status added on either side fails here.
- `aDegradedCompletedReviewNeedsAttention`, `observedIsClosed`, `anUnknownStatusNeedsAttention`.

`ReviewListPageIT` (Testcontainers, seed with `ReviewFixtures`, ids and titles `TEST-`):
- `pagesDoNotOverlapAndCoverEveryRow`: 120 rows → pages `(0,50)`, `(50,50)`, `(100,50)` hold 50, 50, 20 distinct ids,
  `total` 120 on each.
- `tiesInUpdatedAtAreOrderedById`: three rows with one `updated_at` → order is `review_id DESC`, stable across two reads.
- `eachChipFilters`: one row per status (and one degraded `completed`) → each chip's `total` equals its table row
  count; `counts` is the same on every chip's answer.
- `searchMatchesEachField`: one test per field above, with a `CANARY-` value.
- `searchWildcardsAreLiteral`: rows titled `TEST 50% off` and `TEST 50x off`; `q="50%"` finds only the first;
  `q="_"` finds only a row with `_`.
- `archivedRowsOnlyWhenAsked`: an archived row is absent from `items`, `total`, `counts` and tiles unless
  `includeArchived`.
- `tilesCountTheWholeScope`: `completedToday` counts a row updated after `todayFrom` and not one before it; the chip
  filter and `q` do not change tiles.
- `aPagePastTheEndIsEmptyWithTheRealTotal`: `offset` 200 of 120 → `items` empty, `total` 120.

- [ ] **Step 2: Implement** `ReviewChip`, the records, and `listPage`. Two queries: first the page of ids
  (`SELECT review_id FROM review_status rs WHERE <scope> [AND chip] [AND q] ORDER BY updated_at DESC, review_id DESC
  LIMIT ? OFFSET ?`), then the existing summary SQL for those ids only (`WHERE rs.review_id = ANY(?)`), re-ordered in
  Java by the first list; this keeps the three `llm_charge` subqueries off the rows not shown. One more query gives
  `total`, and one `SELECT <ReviewChip.SQL> AS chip, count(*) ... GROUP BY 1` plus the tiles gives `counts` and
  tiles (every chip id and `all` present, zero when empty). Write the scope as two SQL texts (live: `archived_at IS NULL`; all: no
  predicate), not `(? OR ...)`, so the planner can use `review_status_live_updated`.
  `V125`: `CREATE INDEX review_status_page_order ON review_status (updated_at DESC, review_id DESC);` and
  `CREATE INDEX factory_run_page_order ON factory_run (started_at DESC, run_id DESC);`.
  Keep `listSummaries` only if a caller remains after Task 3; otherwise delete it and move its tests to `listPage`.

- [ ] **Step 3: Commit, push, read CI** — `git commit -m "Page and filter reviews on the server"`.
  Expected: `ReviewChipTest`, `ReviewListPageIT` and the updated readmodel tests green.

### Task 3: Reviews endpoint and change notices

**Files:**
- Create: `ws/ReviewChangeNotices.java`
- Modify: `web/ReviewsResource.java` (`list`, line ~66), `ws/ReviewsSocket.java`, `readmodel/ReviewProjection.java`
  (`broadcast` ~2070, `broadcastRemoval` ~2104, `push` ~2112)
- Test: `web/ReviewsListResourceTest.java`, `ws/ReviewChangeNoticesTest.java`, `ws/ReviewsSocketTest.java`,
  `ws/SocketRolesTest.java`, `readmodel/CountedReviewFeed.java`, `readmodel/ReviewArchivalTest.java`

**Interfaces:**
- Consumes: `ReviewPage`, `ReviewListQuery`, `ReviewChip.byId`, `PageParams.parse` (Tasks 1–2).
- Produces:
  - `GET /api/reviews?offset&limit&filter&q&includeArchived&todayFrom` → `ReviewPage` JSON
    (`{items,total,offset,limit,counts,tiles:{inFlight,completedToday,needsAttention}}`). `filter` is `all` or a chip
    id, else 400. `todayFrom` is an ISO-8601 instant, else 400; absent means the start of the current UTC day.
  - `@ApplicationScoped class ReviewChangeNotices` with `void changed(String reviewId)`; `ENDPOINT_ID = "reviews"`,
    `BATCH_MS = 250`. The first id in a window schedules one send 250 ms later; ids that arrive meanwhile join it.
    A package-private constructor takes the sender (`Consumer<String>` for the frame) and a scheduler, for tests.
  - `ReviewsSocket`: `@WebSocket(path = "/api/ws/reviews", endpointId = ReviewChangeNotices.ENDPOINT_ID)`, `@OnOpen`
    returns nothing.

- [ ] **Step 1: Write the failing tests**

`ReviewChangeNoticesTest` (fake scheduler that runs on demand): three `changed` calls for `b`, `a`, `b` before the
timer → one frame `{"changed":["a","b"]}`; a call after the send starts a new window; no call → no frame.
`ReviewsSocketTest`: a viewer connects and receives nothing within 1 s; after a review write, receives one
`{"changed":[id]}`. `SocketRolesTest`: keep the refusal for a user with no role on `/api/ws/reviews`.
`ReviewsListResourceTest`: `filter=nope` → 400; `todayFrom=yesterday` → 400; `limit=201` → 400; a valid call answers
the `ReviewPage` shape. `CountedReviewFeed` and `ReviewArchivalTest`: count notices instead of summary frames; an
archive sends a notice naming the archived id (it replaces `{"removed": id}`).

- [ ] **Step 2: Implement.** `ReviewProjection.broadcast(reviewId)` keeps `attention.refresh()` and then calls
  `notices.changed(reviewId)`; it no longer loads a row or the ledger. `broadcastRemoval` calls `notices.changed`.
  Delete `push(json)` and any helper only it used. `ReviewsResource.list` builds `ReviewListQuery` and calls
  `listPage`.

- [ ] **Step 3: Commit, push, read CI** — `git commit -m "Send review change notices instead of rows"`.
  Expected: the four test classes green; `SocketRolesTest` green.

### Task 4: Runs endpoint pages; runs socket drops its snapshot

**Files:**
- Modify: `factory/FactoryRunProjection.java` (`RunFilter` ~345, `list` ~362–440), `factory/RunResource.java`
  (`list` ~631, `pageSize`), `ws/RunsSocket.java`
- Test: `factory/FactoryRunListTest.java`, `factory/RunResourceTest.java`, `factory/RunsSocketTest.java`

**Interfaces:**
- Consumes: `PageParams`, `ListPage` (Task 1).
- Produces:
  - `record RunFilter(String status, String kind, String reviewId, PageParams page)`.
  - `ListPage<RunListEntry> FactoryRunProjection.list(RunFilter filter)`; `counts` = runs per status over all runs
    (no filter). `listOne(runId)` is unchanged.
  - `GET /api/runs?offset&limit&status&kind&reviewId` → `ListPage` JSON. `MAX_RUN_PAGE` 500 and the clamp go:
    above 200 is a 400. `DEFAULT_RUN_PAGE` goes (Task 1's default is 50).
  - `RunsSocket.@OnOpen` returns nothing; `RunsBroadcaster.push` is unchanged.

- [ ] **Step 1: Write the failing tests**

`FactoryRunListTest`: `pagesDoNotOverlap` (120 `TEST-` runs, three pages, distinct ids, `total` 120);
`tiesInStartedAtAreOrderedByRunId`; `totalFollowsTheFilter` (status, kind, reviewId each narrow `total`);
`countsIgnoreTheFilter`; keep `eachFilterNarrowsRatherThanAnsweringEverything`.
`RunResourceTest`: `limit=201` → 400, `offset=-1` → 400, `limit=abc` → 400; the old clamp test is replaced.
`RunsSocketTest`: open sends nothing; a run write sends one row frame.

- [ ] **Step 2: Implement.** Page the ids first (`SELECT run_id FROM factory_run r WHERE <filters> ORDER BY
  started_at DESC, run_id DESC LIMIT ? OFFSET ?`), then run the existing select with the charge lateral for those ids
  only. This also closes the deferred minor from PR #483 (charges summed over rows before the limit).

- [ ] **Step 3: Commit, push, read CI** — `git commit -m "Page runs on the server and drop the runs snapshot"`.
  Expected: the three test classes and `RunsBroadcasterTest`, `EveryRunWriteIsBroadcastTest` green.

### Task 5: One Pager and list state in the URL

**Files:**
- Create: `components/Pager.tsx`, `hooks/useListParams.ts`
- Modify: `components/work-items/WorkItems.tsx` (lines ~49–70, ~123–127), `index.css` (rename `.work-pages` to
  `.pager`), `spire-ui/docs/WIDGETS.md`
- Test: `components/Pager.test.tsx`, `hooks/useListParams.test.tsx`, `components/work-items/WorkItems.test.tsx`,
  `styles.contract.test.ts` (if it lists `.work-pages`)

**Interfaces:**
- Produces:
  - `export const PAGE_SIZE = 50` (in `useListParams.ts`).
  - `interface PagerProps { offset: number; limit: number; total: number; shown: number; onOffset: (offset: number) => void }`;
    `export default function Pager(props: PagerProps)` — the markup and copy WorkItems has now, in a `div.pager`,
    with `aria-label="Pages"`.
  - `useListParams<F extends string>(filters: readonly F[], fallback: F): { filter: F; q: string; offset: number;
    archived: boolean; setFilter(f: F): void; setQuery(q: string): void; setOffset(o: number): void;
    setArchived(on: boolean): void; clampTo(total: number): void }`. URL keys `filter`, `q`, `page` (1-based),
    `archived` (`1`). Default values are left out of the URL. `setFilter`, `setQuery`, `setArchived` drop `page`.
    Page changes push a history entry; `clampTo` replaces. `clampTo(total)`: when `total > 0` and
    `offset >= total`, set the page to the last one. Other URL keys (`decide`, `history`) are kept.
  - `useDebounced<T>(value: T, ms: number): T` in the same file, for the 300 ms search wait.

- [ ] **Step 1: Write the failing tests**

`Pager.test.tsx`: first page → Previous disabled; "1–50 of 120"; last page "101–120 of 120", Next disabled; total 0 →
"0 items", both disabled; Next calls `onOffset(50)`.
`useListParams.test.tsx` (render in a `MemoryRouter`): `?page=3` → offset 100; `setFilter` drops `page` and keeps
`decide`; `setQuery('x')` drops `page`; `clampTo(60)` on page 3 replaces with `page=2`; `clampTo(0)` does nothing;
Back after `setOffset(50)` returns offset 0; a bad `page=abc` or `page=0` reads as offset 0.
`WorkItems.test.tsx`: the page is in the URL (`?page=2` opens on "51–…"), a filter click resets it.

- [ ] **Step 2: Implement** `Pager`, `useListParams`, `useDebounced`; WorkItems uses both (its offset moves from
  `useState` to the URL). WIDGETS.md: add a row `| A long list | Server pages of 50 (`offset`, `limit` →
  `{items,total,offset,limit,counts}`); `Pager`; filter, search and page in the URL with `useListParams`; a change
  notice re-reads the page | [Pager](../src/components/Pager.tsx), [WorkItems](../src/components/work-items/WorkItems.tsx) |`
  and fix the "A list a person triages" row: it re-reads on a change notice, not on a timer.

- [ ] **Step 3: Commit, push, read CI** — `git commit -m "Share one pager and keep list state in the URL"`.
  Expected: the three test files and `styles.contract.test.ts` green.

### Task 6: Reviews list, review page and sample picker on pages

**Files:**
- Create: `useReviewChanges.ts`
- Modify: `api.ts` (`fetchReviews` ~416, add types), `App.tsx` (~83, ~394–406), `components/ReviewsList.tsx`,
  `components/ReviewsFilters.tsx`, `components/ReviewDetail.tsx` (~57–78), `components/HarnessRunLink.tsx`,
  `components/PromptSamplePicker.tsx` (~36)
- Delete: `useLiveReviews.ts`, `useLiveReviews.test.tsx`
- Test: `useReviewChanges.test.tsx`, `components/ReviewsList.test.tsx`, `App.archived.test.tsx`, `App.routes.test.tsx`,
  `components/ReviewDetail.harness.test.tsx`, `components/PromptSamplePicker.test.tsx`, other `ReviewDetail.*.test.tsx`
  that pass `reviews`

**Interfaces:**
- Consumes: `GET /api/reviews` (Task 3), `{"changed":[ids]}` on `/api/ws/reviews` (Task 3), `Pager`, `useListParams`,
  `useDebounced`, `PAGE_SIZE` (Task 5), `noticeLive`, `invalidateLive` (`liveCache.ts`).
- Produces:
  - `interface ReviewTiles { inFlight: number; completedToday: number; needsAttention: number }`;
    `interface ReviewPage { items: ReviewSummary[]; total: number; offset: number; limit: number;
    counts: Record<ChipFilter, number>; tiles: ReviewTiles }`.
  - `fetchReviewPage(params: { offset: number; limit: number; filter: ChipFilter; q: string; includeArchived: boolean;
    todayFrom: string }): Promise<ReviewPage>`; `fetchReviews` goes.
  - `reviewKeys = { all: ['reviews'], lists: () => ['reviews','list'], list: (p) => ['reviews','list',p],
    sample: () => ['reviews','sample'] }`.
  - `useReviewChanges(): LiveSocketState` — mounted once in `App`. On open: `noticeLive` for `['reviews']`, `['review']`
    and `['review-runs']`. On `{"changed":[ids]}`: `noticeLive(reviewKeys.lists())`, and for each id `noticeLive` of
    `['review-runs', id]` and of every `['review', ...]` query whose key matches the id (`reviewIdOf(workspace, slug,
    pr)` = `review::${workspace}/${slug}#${pr}`, the server's `ReviewIds.reviewId` format). The sample key is not
    re-read by notices.
  - `ReviewDetail` and `HarnessRunLink` no longer take `reviews` / `updatedAt` props for re-reads.

ReviewsList: reads its page with `useQuery({ queryKey: reviewKeys.list(params), queryFn, placeholderData:
keepPreviousData })`, `todayFrom` = local midnight as ISO (recomputed when the 1 s `now` tick crosses midnight), shows
server `counts` on the chips and server `tiles`, and calls `clampTo(total)` after each answer. ReviewsFilters keeps its
chips and props but drops `matchesChip` and `needsAttention` (the server owns the rule). "Show archived" sets `archived`
in the URL.

- [ ] **Step 1: Write the failing tests**

`useReviewChanges.test.tsx` (fake socket as in `useWorkItemChanges.test.tsx`): a notice for `review::TEST-WS/app#7`
re-reads the cached list pages, `['review','TEST-WS','app',7]` and `['review-runs','review::TEST-WS/app#7']`, and not
`['review','TEST-WS','app',8]` nor the sample; an open re-reads all three families.
`ReviewsList.test.tsx`: renders server rows, counts and tiles; a chip click requests `filter=completed&offset=0`;
typing waits 300 ms and sends `q`; `?page=3` with `total` 60 lands on page 2; rows stay during a re-read.
`ReviewDetail.harness.test.tsx`: a notice naming the review re-reads the run link with no `reviews` prop.
`PromptSamplePicker.test.tsx`: reads `offset=0&limit=50` under `['reviews','sample']`.
`App.archived.test.tsx`: the toggle puts `archived=1` in the URL and the request carries `includeArchived=true`.

- [ ] **Step 2: Implement** as above. Delete `useLiveReviews.ts` and its test.

- [ ] **Step 3: Commit, push, read CI** — `git commit -m "Read the reviews list a page at a time"`.
  Expected: the listed test files, `tsc` and `eslint` green.

### Task 7: Runs list on pages; run page re-reads on open

**Files:**
- Modify: `api.ts` (`getRuns` ~1414, `RunFilter` ~1348), `components/Runs.tsx` (~171–200), `useLiveRuns.ts`,
  `hooks/useRunDetail.ts` (~21), `components/HarnessRunLink.tsx`
- Test: `components/Runs.test.tsx`, `useLiveRuns.test.tsx`, `components/RunDetail.test.tsx`,
  `components/ReviewDetail.harness.test.tsx`

**Interfaces:**
- Consumes: `GET /api/runs` (Task 4), row frames on `/api/ws/runs` (unchanged), Task 5's hooks.
- Produces:
  - `interface RunPage { items: RunListEntry[]; total: number; offset: number; limit: number; counts: Record<string, number> }`;
    `getRuns(filter: RunFilter & { offset?: number }): Promise<RunPage>`.
  - `runKeys = { lists: () => ['runs','list'], list: (p) => ['runs','list',p] }`; `useLiveRuns` becomes
    `useRunsPage(params): { page, loading, error, feed }`: any frame or open → `noticeLive(runKeys.lists())`.
    `MAX_LIVE_RUNS`, `sortRuns` and the 200 cap go; `isRunEntry` stays (used by `useRunDetail`).
  - `useRunDetail`: `onOpen` → `invalidateLive(runKey(runId))`; the array-snapshot branch goes.

Runs.tsx: `kind` and `status` move to the URL (`useListParams` with `filter` = status; `kind` as its own key, handled
in the same hook through an extra `string` param, or a second small `useSearchParams` read — the builder's call),
server filtering, `Pager`, and status options labelled with their count from `counts`. The copy "Filters apply to the
newest 200 runs" goes; the empty state reads "No matching runs".

- [ ] **Step 1: Write the failing tests**

`Runs.test.tsx`: a status choice requests `status=failed&offset=0`; "51–100 of 120" on page 2; a frame re-reads the
page; the old "newest 200" copy is gone. `RunDetail.test.tsx`: a socket open re-reads the run. `useLiveRuns.test.tsx`
→ rename to `useRunsPage.test.tsx`: a frame for a run not on the page still re-reads (the server decides).
`ReviewDetail.harness.test.tsx`: the link reads `items` from the page answer.

- [ ] **Step 2: Implement** as above.

- [ ] **Step 3: Commit, push, read CI** — `git commit -m "Read the runs list a page at a time"`.
  Expected: the listed test files, `tsc` and `eslint` green.

### Task 8: Records

**Files:**
- Modify: `docs/HISTORY.md`, `docs/UNVERIFIED.md`, `CLAUDE.md` (Status bullet; the live-data convention sentences
  that say the reviews list takes a snapshot and frames), `docs/superpowers/specs/2026-12-02-server-pagination-design.md`
  (Status line: built)

- [ ] **Step 1: Write.** HISTORY: what shipped and **Upgrading**: `GET /api/reviews` and `GET /api/runs` change shape,
  roll the orchestrator and the UI together, an open tab needs a reload, V125 adds two indexes. UNVERIFIED: "Server
  pages" — not live-proven: a list over many real rows, the index chosen by the planner, a notice storm during a busy
  hour. CLAUDE.md: one Status bullet; the reviews list now follows a change feed like work items.

- [ ] **Step 2: Commit, push, read CI** — `git commit -m "Document server pages"`. Expected: all checks green.

---

## Amendments after the plan review (binding: where they differ, they override the task text above)

**All socket tests (Tasks 3, 4).** No snapshot means no sync point: a write right after the handshake can find no
subscriber. Copy `work/WorkItemsSocketTest.java:75-84`: write until a first frame arrives, then assert. Rewrite all of
`factory/RunsSocketTest.java` (snapshot equality at ~61-72 and ~132 goes). "Nothing on open" is asserted as "the first
frame received is the one caused by our write".

**Shared test database (Tasks 2, 4).** Never assert an absolute `total`, `counts` or tile. Reviews: scope each test
with a unique `CANARY-<uuid>` in the title and filter with `q`; assert `counts` and tiles as before/after deltas. Runs:
scope with a unique `reviewId` per test; assert `counts` as deltas.

**Task 2, chip parity.** Add `ReviewChipSqlParityIT`: for every status in `KNOWN_STATUSES` × `degraded` true/false,
plus `CANARY-unknown`, `SELECT <ReviewChip.SQL> FROM (VALUES ...) rs(status, degraded)` equals `ReviewChip.of(...)`.
The union parse in `ReviewChipTest` strips `//` comments before it reads quoted members.

**Task 2 → 3, `listSummaries`.** Task 2 adds `listPage` and keeps `listSummaries`. Add a package-private test helper
`ReviewProjection.summaryOf(String reviewId)` (one-row summary read, the same SQL as the page's second query) and
change the ~25 `listSummaries(false).stream().filter(...)` test sites to it (`ReviewProjectionPriorRunIT`,
`ReviewProjectionTest`, `ReviewListSeverityCountsIT`, `ReviewListVendorBadgeTest`, `SeatCostProjectionIT`,
`PurgedChargeIsolationIT`, `ReviewProjectionConversationFindingTest`, `ReviewArchivalTest`). Task 3 deletes
`listSummaries` once `ReviewsResource` and `ReviewsSocket` stop calling it.

**Task 2, V125.** Replace both review order indexes instead of adding a third: drop `idx_review_status_updated` (V2) and
`review_status_live_updated` (V32); create `review_status_page_order (updated_at DESC, review_id DESC)` and
`review_status_live_page_order (updated_at DESC, review_id DESC) WHERE archived_at IS NULL`. Keep
`factory_run_page_order`. The id page, `total` and `counts` are separate statements; a comment says a row that moves
between them is put right by the next notice (the spec accepts drift).

**Task 3, counting broadcasts.** `CountedReviewFeed` injects a recording `ReviewChangeNotices` subclass and tests count
`changed(reviewId)` calls, not frames, so a double broadcast still fails (`review/run/ReplyEndingBroadcastsIT.java`,
the PR #457 guard). Only `ReviewChangeNoticesTest` checks batching. `ReviewChangeNotices` is thread-safe (`broadcast`
runs on consumer threads): one lock around the pending set and the "scheduled" flag. Every hand-built
`new ReviewProjection()` that reaches `broadcast` sets the `notices` field: `CountedReviewFeed.java:50`,
`ReviewListVendorBadgeTest.java:76,99`, `factory/WorkRunChargeProof.java:39`. Delete the single-row ledger helpers
(`latestModelFor`, `cumulativeCost`, `unpricedCallsFor`, `seatCostFor`) and the `OpenConnections` field if nothing
else uses them.

**Task 3, more tests to change.** `web/ReviewArchiveResourceTest.java:68-79` (reads `items`),
`readmodel/SeatCostProjectionIT.java:58-67` and `readmodel/ReviewProjectionConversationFindingTest.java:477-493`
(read the summary through `summaryOf`, not a frame), `review/run/ReplyEndingBroadcastsIT.java`,
`readmodel/AnsweringMarksBroadcastIT.java`, `readmodel/CountedReviewFeedTest.java` (count `changed` calls).

**Task 4, more tests to change.** `factory/RunResourceTest.java`: `limit=500` (lines ~172, 216, 262, 264, 280, 1062)
becomes `limit=200`; array bodies (~174-190, 282) read `items.`; the message check at ~239 becomes the `PageParams`
sentence. `factory/RunAgentStartedTest.java:107` reads `items`, and `:127` builds `RunFilter` with
`new PageParams(0, 200)`.

**Task 5.** `clampTo(total)`: when `total === 0 && offset > 0`, drop `page`; never call it on placeholder data
(`isPlaceholderData`). Test: a filter that empties page 2 lands on page 1 with "0 items". `setQuery` replaces the
history entry (Back does not walk through typing); the search box keeps local text that follows the URL on Back; `q` is
trimmed and blank means no search. In WorkItems a filter click still closes the decision panel and history, as
`choose` does today (`WorkItems.tsx:68`): `useListParams` takes `resetKeys: readonly string[]` dropped with `page`.

**Task 6.** `reviewDetailKey` is `['review', workspace, slug, pr]` with `pr` a **string** (`api.ts:422`); tests use
`'7'`. Match from the key forward (`review::${ws}/${slug}#${pr}`); never parse an id (a GitLab workspace holds `/`).
`noticeLive` takes `(client, { queryKey })`. On open re-read `reviewKeys.lists()`, `['review']` and `['review-runs']`,
not `['reviews']` (that would re-read the sample). Move the chip rules guarded by `render.checks.test.tsx`,
`render.degraded.test.tsx`, `render.refused.test.tsx` into `ReviewChipTest` cases and drop those imports. Also update
`components/PromptsSettings.test.tsx:157` (spies `fetchReviews`).

**Task 7.** Status options are **not** labelled with counts (counts ignore `kind`, so a label could disagree with the
rows). `counts` stays in the answer. `components/RunDetail.test.tsx:15` mocks `getRuns` with a page.

**Task 8, more docs.** `README.md:52`, `spire-ui/README.md`, the javadoc of `ReviewSummary.java:6`, `ReviewsSocket`
and `archiveReview` (`ReviewProjection.java:1207-1210`). HISTORY notes the Work items page ceiling rising from 100 to
200, and `observed` now counted under Closed.
