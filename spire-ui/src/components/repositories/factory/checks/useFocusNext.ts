import { useEffect, useRef } from 'react';

/**
 * Moves the focus after a change that removes or moves the element that had it, so a person without a mouse goes on
 * from there. The names are those of `data-focus`; the first one that is on screen and not disabled gets the focus.
 */
export function useFocusNext<T extends HTMLElement>() {
  const root = useRef<T>(null);
  const next = useRef<string[]>([]);
  useEffect(() => {
    const names = next.current;
    next.current = [];
    for (const name of names) {
      const found = root.current?.querySelector<HTMLElement>(`[data-focus="${name}"]:not(:disabled)`);
      if (found) {
        found.focus();
        return;
      }
    }
  });
  const focusNext = (...names: string[]) => { next.current = names; };
  return { root, focusNext };
}
