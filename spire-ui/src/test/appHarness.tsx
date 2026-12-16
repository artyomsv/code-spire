import { useLocation } from 'react-router';

/**
 * Pieces every test that renders the whole `App` needs. jsdom has no WebSocket, and App opens its feeds on mount; this
 * stub only has to exist and stay quiet. Unlike the harnesses in `useReviewChanges` and `AttentionBell`, nothing that
 * uses it pushes a frame, so it deliberately does not grow their fixture APIs.
 */
export class SilentSocket {
  onmessage: ((ev: { data: string }) => void) | null = null;
  onclose: (() => void) | null = null;
  onerror: (() => void) | null = null;
  constructor(public url: string) {}
  close() {}
}

/** A fetch answer that serves `payload` as JSON. */
export const jsonResponse = (payload: unknown) => ({
  ok: true, status: 200, json: async () => payload, text: async () => JSON.stringify(payload),
});

/** Where the router ended up — for the redirect tests, which must see the query survive. */
export function LocationProbe() {
  const location = useLocation();
  return <span data-testid="url">{location.pathname + location.search}</span>;
}
