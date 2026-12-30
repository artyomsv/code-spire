import { useEffect } from 'react';
import { useSearchParams } from 'react-router';

export type ItemPanel = 'prepare';

/** The panel the address names (`?prepare=1`). Opening and closing it leaves the open step as it is. */
export function useItemPanel() {
  const [params, setParams] = useSearchParams();
  // An address from before decisions moved onto the page. Without a step the page opens the one that waits.
  const isOldDecision = params.has('decide');
  useEffect(() => {
    if (!isOldDecision) return;
    setParams(current => {
      const next = new URLSearchParams(current);
      next.delete('decide');
      next.delete('step');
      return next;
    }, { replace: true });
  }, [isOldDecision, setParams]);
  function show(name: ItemPanel | null) {
    setParams(current => {
      const next = new URLSearchParams(current);
      next.delete('prepare');
      if (name) next.set(name, '1');
      return next;
    });
  }
  const asked: ItemPanel | null = params.get('prepare') ? 'prepare' : null;
  return { asked, open: (name: ItemPanel) => show(name), close: () => show(null) };
}
