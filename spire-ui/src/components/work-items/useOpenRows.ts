import { useState } from 'react';

/** Which rows of a cut list are open. A row that a person reads never leaves the list because a newer one came above it. */
export function useOpenRows(least: number) {
  const [open, setOpen] = useState<ReadonlySet<string>>(new Set());
  const setRow = (key: string, isOpen: boolean) => setOpen(current => {
    if (current.has(key) === isOpen) return current;
    const next = new Set(current);
    if (isOpen) next.add(key); else next.delete(key);
    return next;
  });
  /** How many rows to show: at least the first ones, and down to the last open one. */
  const reach = (keys: string[]) => Math.max(least, keys.map(key => open.has(key)).lastIndexOf(true) + 1);
  return { open, setRow, reach };
}
