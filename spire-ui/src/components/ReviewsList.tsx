import { useEffect, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router';
import { fetchReviewPage, reviewKeys, type ReviewPageParams, type ReviewSummary } from '../api';
import { isLeavingForAuth } from '../auth';
import { PAGE_SIZE, useDebounced, useListParams } from '../hooks/useListParams';
import { ago, archivedBadge, CopyableValue, providerLabel, shortSha } from '../render';
import { PrStateIcon, ProviderIcon } from './ReviewIcons';
import { findCell, miniPipeline, modelIcons } from './ReviewRowCells';
import { listStatusCell } from './ReviewStatusIcon';
import RowFocusSummary from './RowFocusSummary';
import { reviewCost, reviewSeatPart } from '../costDisplay';
import { CostPair } from './CostText';
import Pager from './Pager';
import ReviewsFilters, { CHIP_IDS } from './ReviewsFilters';

const NO_ROWS: ReviewSummary[] = [];
const NO_COUNTS = { all: 0, reviewing: 0, completed: 0, failed: 0, closed: 0 };

/** The viewer's local midnight of the day `now` falls in, as an instant: where the Completed · today tile starts. */
function startOfDay(now: number): string {
  const day = new Date(now);
  day.setHours(0, 0, 0, 0);
  return day.toISOString();
}

/** The search box's text, sent once typing pauses; a URL change (Back, a shared link) puts its search in the box. */
function useSearchText(q: string, setQuery: (q: string) => void) {
  const [text, setText] = useState(q);
  const settled = useDebounced(text, 300);
  // eslint-disable-next-line react-hooks/exhaustive-deps -- setQuery is a new function each render; the text decides
  useEffect(() => { if (settled.trim() !== q) setQuery(settled); }, [settled]);
  // eslint-disable-next-line react-hooks/exhaustive-deps -- only a URL change that the box did not make moves the box
  useEffect(() => { if (q !== settled.trim()) setText(q); }, [q]);
  return [text, setText] as const;
}

/**
 * The reviews list: one page at a time from the server, which filters, searches, counts and sums the tiles. The
 * chip, the search, the page and Show archived live in the URL. A change notice re-reads the page
 * (`useReviewChanges`, mounted in `App`).
 */
export default function ReviewsList() {
  const navigate = useNavigate();
  const list = useListParams({ filters: CHIP_IDS, fallback: 'all' });
  const [text, setText] = useSearchText(list.q, list.setQuery);

  // Tick `now` each second so relative times keep ticking, and so "today" moves on at midnight.
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    const t = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(t);
  }, []);

  const params: ReviewPageParams = {
    offset: list.offset,
    limit: PAGE_SIZE,
    filter: list.filter,
    q: list.q,
    includeArchived: list.archived,
    todayFrom: startOfDay(now),
  };
  // Keyed on everything it answers, so a read for another page can never land here; the old rows stay on screen
  // while the next page is read.
  const read = useQuery({ queryKey: reviewKeys.list(params), queryFn: () => fetchReviewPage(params), placeholderData: keepPreviousData });
  const page = read.data;
  const settledTotal = page && !read.isPlaceholderData ? page.total : undefined;
  // A page left past the end (its last rows closed or were filtered away) moves back onto the list.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { if (settledTotal !== undefined) list.clampTo(settledTotal); }, [settledTotal]);

  const rows = page?.items ?? NO_ROWS;
  const summary = page?.tiles;
  // A failure while the window leaves for a login or a logout is that departure, not something to report.
  const error = read.error && !isLeavingForAuth() ? read.error.message : null;
  const loading = page === undefined && error === null;

  const open = (r: ReviewSummary) => navigate(`/r/${r.workspace}/${r.slug}/${r.pr}`);

  return (
    <section className="content" id="view-list">
      <div className="summary">
        <div className="stat s-live">
          <div className="k">In flight</div>
          <div className="v tnum" id="s-live">
            {summary?.inFlight ?? '—'}
          </div>
        </div>
        <div className="stat s-good">
          <div className="k">Completed · today</div>
          <div className="v tnum">{summary?.completedToday ?? '—'}</div>
        </div>
        <div className="stat s-crit">
          <div className="k">Needs attention</div>
          <div className="v tnum">{summary?.needsAttention ?? '—'}</div>
        </div>
        <div className="stat s-neutral">
          <div className="k">Median review</div>
          <div className="v tnum">—</div>
        </div>
      </div>

      <ReviewsFilters
        query={text}
        onQueryChange={setText}
        filter={list.filter}
        onFilterChange={list.setFilter}
        counts={page?.counts ?? NO_COUNTS}
        showArchived={list.archived}
        onShowArchivedChange={list.setArchived}
      />

      <div className="tablewrap">
        <div className="thead">
          <div>Status</div>
          <div className="h-state">PR</div>
          <div className="h-prov">Provider</div>
          <div>Pull request</div>
          <div className="h-author">Author</div>
          <div className="h-title">Title</div>
          <div className="h-commit">Commit</div>
          <div className="h-mini">Pipeline</div>
          <div className="cell-r">Findings</div>
          <div className="h-model">Model</div>
          <div className="cell-r">Cost</div>
          <div className="cell-r">Updated</div>
        </div>
        <div id="rows">
          {error ? (
            <div style={{ padding: '26px 18px', color: 'var(--crit)', fontSize: 13 }}>{error}</div>
          ) : loading ? (
            <div style={{ padding: '26px 18px', color: 'var(--text-3)', fontSize: 13 }}>Loading…</div>
          ) : (
            rows.map((r) => {
              return (
                // The row is the one keyboard stop: its marks are not. Its accessible name (from its content, the
                // marks' and the pipeline's labels included) carries the words they dropped, and on keyboard focus
                // RowFocusSummary shows them in one line. Enter opens the detail (WIDGETS.md, "Compact review marks").
                <div
                  key={r.id}
                  className={`row ${r.status === 'superseded' || r.archivedAt ? 'faded' : ''}`}
                  data-id={r.id}
                  tabIndex={0}
                  role="button"
                  onClick={() => open(r)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter') open(r);
                  }}
                >
                  <div className="status-cell">
                    {listStatusCell(r)}
                  </div>
                  <div className="state-cell">
                    <PrStateIcon prState={r.prState} />
                  </div>
                  <div className="prov-cell">
                    <ProviderIcon provider={providerLabel(r)} />
                  </div>
                  <div style={{ minWidth: 0 }}>
                    <div className="repo">
                      {r.repo}
                      <span className="pr">#{r.pr}</span>
                      {archivedBadge(r.archivedAt)}
                    </div>
                    <div className="sub">
                      <CopyableValue text={r.branch} copyTitle="Copy branch" />
                    </div>
                  </div>
                  <div className="author-cell" title={r.authorId ? `@${r.author} · ${r.authorId}` : `@${r.author}`}>
                    <div className="mono ellip">@{r.author}</div>
                    {r.authorId && <div className="sub mono ellip">{r.authorId}</div>}
                  </div>
                  <div className="title-cell">
                    <CopyableValue text={r.title} copyTitle="Copy title" />
                  </div>
                  <div className="commit-cell">
                    <CopyableValue text={r.sha} display={shortSha(r.sha)} mono copyTitle="Copy commit hash" />
                  </div>
                  <div className="cell-mini">{miniPipeline(r.status, r.stage)}</div>
                  <div className="cell-r">{findCell(r)}</div>
                  <div className="model-cell">{modelIcons(r)}</div>
                  <div className="cell-r">
                    <span className="mono"><CostPair cost={reviewCost(r)} seat={reviewSeatPart(r)} /></span>
                  </div>
                  <div className="cell-r">
                    <span className="time">{ago(r.updatedAt)}</span>
                  </div>
                  <RowFocusSummary review={r} />
                </div>
              );
            })
          )}
        </div>
      </div>
      {page && <Pager offset={page.offset} limit={page.limit} total={page.total} shown={rows.length} onOffset={list.setOffset} />}
    </section>
  );
}
