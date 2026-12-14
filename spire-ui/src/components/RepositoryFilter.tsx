import type { ReviewRepository } from '../reviewListTypes';
import Select, { type SelectOption } from './Select';

export interface RepositoryChoice {
  /** The repositories the list holds. */
  listed: ReviewRepository[];
  /** The chosen repository's key, or empty for all. */
  chosen: string;
  onChoose: (key: string) => void;
}

const nameOf = (r: ReviewRepository) => `${r.workspace}/${r.slug}`;

/**
 * "All repositories", then each one as `workspace/slug`, with its forge when two share that name. A chosen repository
 * the list no longer holds (its reviews are archived, or the address was typed) stays listed, so the menu always shows
 * what narrows the list.
 */
function optionsFor(listed: ReviewRepository[], chosen: string): SelectOption[] {
  const options = listed.map((r) => {
    const shared = listed.some((other) => other.key !== r.key && nameOf(other) === nameOf(r));
    return { value: r.key, label: shared ? `${nameOf(r)} · ${r.providerType || 'unknown forge'}` : nameOf(r) };
  });
  if (chosen && !listed.some((r) => r.key === chosen)) {
    options.push({ value: chosen, label: chosen.slice(chosen.indexOf(':') + 1) });
  }
  return [{ value: '', label: 'All repositories' }, ...options];
}

/** The reviews list's repository menu: one repository, or all of them. */
export default function RepositoryFilter({ listed, chosen, onChoose }: RepositoryChoice) {
  return (
    <Select className="filter-repo" ariaLabel="Repository" value={chosen} onChange={onChoose}
      options={optionsFor(listed, chosen)} />
  );
}
