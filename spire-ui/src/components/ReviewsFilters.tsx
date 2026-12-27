import type { ChipFilter } from '../api';
import RepositoryFilter, { type RepositoryChoice } from './RepositoryFilter';
import SearchField from './SearchField';

export type { ChipFilter };

const CHIPS: { f: ChipFilter; label: string }[] = [
  { f: 'all', label: 'All' },
  { f: 'reviewing', label: 'Reviewing' },
  { f: 'completed', label: 'Completed' },
  { f: 'failed', label: 'Needs attention' },
  { f: 'closed', label: 'No result' },
];

/** The chips' ids, in order: the filters the reviews list's URL may name. */
export const CHIP_IDS: readonly ChipFilter[] = CHIPS.map((c) => c.f);

interface Props {
  query: string;
  onQueryChange: (query: string) => void;
  repository: RepositoryChoice;
  filter: ChipFilter;
  onFilterChange: (filter: ChipFilter) => void;
  counts: Record<ChipFilter, number>;
  showClosed: boolean;
  onShowClosedChange: (show: boolean) => void;
  showArchived: boolean;
  onShowArchivedChange: (show: boolean) => void;
}

/**
 * The reviews table's filter bar.
 *
 * <p>The repository is a scope, not a chip: the chip counts follow it.
 *
 * <p>Show merged and closed and Show archived are deliberately NOT chips. A chip picks among the reviews the list
 * holds, and its count says how many; these change which reviews the list holds at all, so the chip counts change with
 * them. Which chip a status falls under is the server's rule (`ReviewChip`); the bar only shows its counts. The
 * `closed` chip holds reviews that ended without a result, so it is not named after a closed pull request.
 */
export default function ReviewsFilters({
  query,
  onQueryChange,
  repository,
  filter,
  onFilterChange,
  counts,
  showClosed,
  onShowClosedChange,
  showArchived,
  onShowArchivedChange,
}: Props) {
  return (
    <div className="filters">
      <SearchField label="Filter reviews" placeholder="repo, PR #, author, sha…" value={query} onChange={onQueryChange} />
      <RepositoryFilter {...repository} />
      <div className="chips" id="chips">
        {CHIPS.map((c) => (
          <button
            key={c.f}
            type="button"
            className={`chip ${filter === c.f ? 'on' : ''}`}
            data-f={c.f}
            aria-pressed={filter === c.f}
            onClick={() => onFilterChange(c.f)}
          >
            {c.label} <span className="n">{counts[c.f] ?? 0}</span>
          </button>
        ))}
      </div>
      <label className="toggle-scope">
        <input type="checkbox" checked={showClosed} onChange={(e) => onShowClosedChange(e.target.checked)} />
        Show merged and closed
      </label>
      <label className="toggle-scope">
        <input
          type="checkbox"
          checked={showArchived}
          onChange={(e) => onShowArchivedChange(e.target.checked)}
        />
        Show archived
      </label>
    </div>
  );
}
