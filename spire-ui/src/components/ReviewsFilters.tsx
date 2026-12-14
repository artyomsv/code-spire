import type { ChipFilter, ReviewRepository } from '../api';
import Select, { type SelectOption } from './Select';

export type { ChipFilter };

const CHIPS: { f: ChipFilter; label: string }[] = [
  { f: 'all', label: 'All' },
  { f: 'reviewing', label: 'Reviewing' },
  { f: 'completed', label: 'Completed' },
  { f: 'failed', label: 'Needs attention' },
  { f: 'closed', label: 'Closed' },
];

/** The chips' ids, in order: the filters the reviews list's URL may name. */
export const CHIP_IDS: readonly ChipFilter[] = CHIPS.map((c) => c.f);

/**
 * "All repositories", then each one as `workspace/slug`, with its forge when two share that name. A chosen repository
 * the list no longer holds (its reviews are archived, or the address was typed) stays listed, so the menu always shows
 * what narrows the list.
 */
function repositoryOptions(repositories: ReviewRepository[], chosen: string): SelectOption[] {
  const nameOf = (r: ReviewRepository) => `${r.workspace}/${r.slug}`;
  const options = repositories.map((r) => {
    const shared = repositories.some((other) => other.key !== r.key && nameOf(other) === nameOf(r));
    return { value: r.key, label: shared ? `${nameOf(r)} · ${r.providerType || 'unknown forge'}` : nameOf(r) };
  });
  if (chosen && !repositories.some((r) => r.key === chosen)) {
    options.push({ value: chosen, label: chosen.slice(chosen.indexOf(':') + 1) });
  }
  return [{ value: '', label: 'All repositories' }, ...options];
}

interface Props {
  query: string;
  onQueryChange: (query: string) => void;
  repositories: ReviewRepository[];
  /** The chosen repository's key, or empty for all. */
  repo: string;
  onRepoChange: (repo: string) => void;
  filter: ChipFilter;
  onFilterChange: (filter: ChipFilter) => void;
  counts: Record<ChipFilter, number>;
  showArchived: boolean;
  onShowArchivedChange: (show: boolean) => void;
}

/**
 * The reviews table's filter bar.
 *
 * <p>The repository is a scope, not a chip: the chip counts follow it.
 *
 * <p>Show archived is deliberately NOT another chip. A chip picks among the reviews the list holds, and its count
 * says how many; this one changes which reviews the list holds at all, so the chip counts change with it. Which chip
 * a status falls under is the server's rule (`ReviewChip`); the bar only shows its counts.
 */
export default function ReviewsFilters({
  query,
  onQueryChange,
  repositories,
  repo,
  onRepoChange,
  filter,
  onFilterChange,
  counts,
  showArchived,
  onShowArchivedChange,
}: Props) {
  return (
    <div className="filters">
      <div className="search">
        <svg width="14" height="14" viewBox="0 0 16 16" fill="none">
          <circle cx="7" cy="7" r="4.5" stroke="currentColor" strokeWidth="1.4" />
          <path d="M11 11l3 3" stroke="currentColor" strokeWidth="1.4" />
        </svg>
        <input
          placeholder="repo, PR #, author, sha…"
          aria-label="Filter reviews"
          value={query}
          onChange={(e) => onQueryChange(e.target.value)}
        />
      </div>
      <Select className="filter-repo" ariaLabel="Repository" value={repo} onChange={onRepoChange}
        options={repositoryOptions(repositories, repo)} />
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
      <label className="toggle-archived">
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
