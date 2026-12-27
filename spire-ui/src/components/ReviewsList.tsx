import { useEffect, useRef, useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useLocation, useNavigate } from 'react-router';
import { fetchReviewPage, reviewKeys, type ReviewPageParams, type ReviewSummary } from '../api';
import { isLeavingForAuth } from '../auth';
import { PAGE_SIZE, useListParams, useSearchText } from '../hooks/useListParams';
import type { ReviewRepository } from '../reviewListTypes';
import { ago, archivedBadge, CopyableValue, providerLabel, shortSha } from '../render';
import { PrStateIcon, ProviderIcon } from './ReviewIcons';
import { costCell, modelIcons } from './ReviewPayerCells';
import { findCell, miniPipeline } from './ReviewRowCells';
import { listStatusCell } from './ReviewStatusIcon';
import RowFocusSummary from './RowFocusSummary';
import Pager from './Pager';
import { fromList } from './ReviewsBackLink';
import ReviewsFilters, { CHIP_IDS } from './ReviewsFilters';

const NO_ROWS: ReviewSummary[] = [];
const NO_REPOSITORIES: ReviewRepository[] = [];
const NO_COUNTS = { all: 0, reviewing: 0, completed: 0, failed: 0, closed: 0 };

/** An empty page. While merged and closed pull requests are left out, it says so and offers them. */
function NoReviews({ closedShown, onShowClosed }: { closedShown: boolean; onShowClosed: () => void }) {
  return (
    <div className="list-empty">
      {closedShown ? 'No reviews match.' : 'No open pull requests match.'}
      {!closedShown && (
        <button type="button" className="btn-ghost" onClick={onShowClosed}>
          Look in merged and closed too
        </button>
      )}
    </div>
  );
}

/**
 * The reviews list: one page at a time from the server, which filters, searches and counts. It holds open pull requests
 * until Show merged and closed is checked. The repository, the chip, the search, the page and both checkboxes live in
 * the URL, and an opened review is told it, so its back link returns to the same rows. A change notice re-reads the page
 * (`useReviewChanges`, mounted in `App`).
 */
export default function ReviewsList() {
  const navigate = useNavigate();
  const { search } = useLocation();
  const list = useListParams({ filters: CHIP_IDS, fallback: 'all' });
  const [text, setText] = useSearchText(list.q, list.setQuery);

  // Render each second so relative times keep ticking.
  const [, setNow] = useState(() => Date.now());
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
    openOnly: !list.closed,
    repo: list.repo,
  };
  // Keyed on everything it answers, so a read for another page can never land here; the old rows stay on screen
  // while the next page is read.
  const read = useQuery({ queryKey: reviewKeys.list(params), queryFn: () => fetchReviewPage(params), placeholderData: keepPreviousData });
  const page = read.data;
  const settledTotal = page && !read.isPlaceholderData ? page.total : undefined;
  // A page left past the end (its last rows closed or were filtered away) moves back onto the list. Two cached pages can
  // have one total, so the page asked for counts too.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  useEffect(() => { if (settledTotal !== undefined) list.clampTo(settledTotal); }, [settledTotal, list.offset]);

  const rows = page?.items ?? NO_ROWS;
  // A failure while the window leaves for a login or a logout is that departure, not something to report.
  const error = read.error && !isLeavingForAuth() ? read.error.message : null;
  // Without rows, only a settled total of zero says that nothing matches: placeholder data is the last page's, and a
  // page past the end is about to move back.
  const loading = error === null && rows.length === 0 && settledTotal !== 0;

  // The query of the rows on screen. While the next page is read they are still the last one's, and so is the way back.
  const shownSearch = useRef(search);
  useEffect(() => { if (!read.isPlaceholderData) shownSearch.current = search; }, [read.isPlaceholderData, search]);

  const open = (r: ReviewSummary) => navigate(`/r/${r.workspace}/${r.slug}/${r.pr}`, fromList(shownSearch.current));

  return (
    <section className="content" id="view-list">
      <ReviewsFilters
        query={text}
        onQueryChange={setText}
        repository={{ listed: page?.repositories ?? NO_REPOSITORIES, chosen: list.repo, onChoose: list.setRepo }}
        filter={list.filter}
        onFilterChange={list.setFilter}
        counts={page?.counts ?? NO_COUNTS}
        closed={{ on: list.closed, onChange: list.setClosed }}
        archived={{ on: list.archived, onChange: list.setArchived }}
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
          ) : rows.length === 0 ? (
            <NoReviews closedShown={list.closed} onShowClosed={() => list.setClosed(true)} />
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
                    <span className="mono">{costCell(r)}</span>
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
