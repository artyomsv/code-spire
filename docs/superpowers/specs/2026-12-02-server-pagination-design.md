# Pages cut by the server

Status: approved 2026-12-02; built 2026-12-02 on `feat/server-pages` (PR #484), not live-proven. PR 2 of 2, after `2026-12-02-seat-costs-design.md` is merged.

## Why

The reviews list sends every review to every browser, on load and on every reconnect. The runs list stops at the
newest 200. Only Work items has pages. The operator decided that the server cuts the pages.

## Goals

- One paging rule for the whole dashboard, 50 rows a page, written in `spire-ui/docs/WIDGETS.md`.
- Reviews, Runs and Work items use it. Live updates, search and filter counts keep working over all rows.

## Non-goals

Page numbers to jump to, a page size control, infinite scroll. Settings lists stay whole: they grow with setup, not
with traffic. The dead-letter list is a later step.

## Approaches

- **Server pages with a change notice (chosen).** The socket says "this changed", and the screen reads its page
  again. Work items already works this way.
- **Browser pages over all rows.** Smallest, but it still loads everything. The operator rejected it.
- **Server pages with rows pushed over the socket.** The browser cannot know if a changed row belongs on its page, so
  pages drift.
- Offset or cursor: offset, because Work items uses it and the screen shows "51–100 of 240". A row that moves during
  paging is corrected by the next notice.

## Design

- **Contract.** `?offset=&limit=` (default 50, at most 200, a bad value is a 400) answers
  `{items, total, offset, limit, counts}`, the shape Work items has now.
- **`GET /api/reviews`** takes `filter` (the five chips), `q`, `includeArchived` and `todayFrom` (the start of the
  viewer's day). It also answers the summary tiles (in flight, completed today, needs attention). `total` follows the
  filter and the search; `counts` covers all rows, as today. Order: `updated_at` descending, then review id. `q`
  matches the same fields as today, as plain text (`%` and `_` are escaped).
- **One chip rule.** The status-to-chip rule moves to the server, with a test that every status is in exactly one chip
  besides All. The UI copy goes.
- **`/api/ws/reviews`** sends `{"changed":[ids]}`, batched for 250 ms, and no snapshot. The list re-reads its page
  through `noticeLive` on each notice and each open. The review page re-reads when its own id is named.
- **`GET /api/runs`** gets the same contract with its kind, status and review filters. `/api/ws/runs` keeps its row
  frames for the run page and drops the snapshot. The list treats a frame as a notice.
- **UI.** One `Pager` component (Previous page, "1–50 of 240", Next page). Filter, search and page are in the URL, so
  Back works. A new filter or search starts at page 1. A page past the end goes to the last page. The old rows stay on
  screen during a re-read. Search waits 300 ms after typing.
- **Other readers.** The prompt sample picker reads the newest 50 reviews under its own key. `HarnessRunLink` reads
  the new runs shape.

## Upgrade

`GET /api/reviews` and `GET /api/runs` change shape. Roll the orchestrator and the UI together; an open tab needs a
reload. Record it in `docs/HISTORY.md`.

## Tests (CI only)

- Server: page edges, ties in order, each chip, each search field, escaped wildcards, archived rows, refused values.
- Socket: one notice per change, none on open, roles still refused.
- UI: pager edges, filter resets the page, a notice re-reads, an emptied last page, Back.

## Left to the builder

Index choice for the order, and names inside the code.
