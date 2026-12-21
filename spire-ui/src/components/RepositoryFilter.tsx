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

/** `workspace/slug`, then the forge when another repository has that name, then the host when the forge is the same too. */
function labelOf(r: ReviewRepository, listed: ReviewRepository[]): string {
  const namesakes = listed.filter((other) => other.key !== r.key && nameOf(other) === nameOf(r));
  if (!namesakes.length) return nameOf(r);
  const forge = `${nameOf(r)} · ${r.providerType || 'unknown forge'}`;
  const sameForge = namesakes.some((other) => other.providerType === r.providerType);
  return sameForge && r.forgeHost ? `${forge} · ${r.forgeHost}` : forge;
}

/**
 * "All repositories", then each one by its label. A chosen repository
 * the list no longer holds (its reviews are archived, or the address was typed) stays listed, so the menu always shows
 * what narrows the list.
 */
function optionsFor(listed: ReviewRepository[], chosen: string): SelectOption[] {
  const options = listed.map((r) => ({ value: r.key, label: labelOf(r, listed) }));
  if (chosen && !listed.some((r) => r.key === chosen)) {
    options.push({ value: chosen, label: chosen.slice(chosen.indexOf(':') + 1) });
  }
  return [{ value: '', label: 'All repositories' }, ...options];
}

/** A list's repository menu: one repository, or all of them. */
export default function RepositoryFilter({ listed, chosen, onChoose }: RepositoryChoice) {
  return (
    <Select className="filter-repo" ariaLabel="Repository" value={chosen} onChange={onChoose}
      options={optionsFor(listed, chosen)} />
  );
}
