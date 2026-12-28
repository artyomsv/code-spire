import { useSearchParams } from 'react-router';

export type ItemPanel = 'decide' | 'prepare';

/** The panel the address names (`?decide=1`, `?prepare=1`). Opening and closing one leaves the open step as it is. */
export function useItemPanel() {
  const [params, setParams] = useSearchParams();
  function show(name: ItemPanel | null) {
    setParams(current => {
      const next = new URLSearchParams(current);
      next.delete('decide');
      next.delete('prepare');
      if (name) next.set(name, '1');
      return next;
    });
  }
  const asked: ItemPanel | null = params.get('decide') ? 'decide' : params.get('prepare') ? 'prepare' : null;
  return { asked, open: (name: ItemPanel) => show(name), close: () => show(null) };
}
