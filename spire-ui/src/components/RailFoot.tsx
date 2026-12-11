import type { Me } from '../auth';

interface RailFootProps {
  /** The session probe's answer: null when `/api/me` could not be read. */
  me: Me | null;
}

/**
 * The rail's last line: whether the orchestrator answered, and which version it runs.
 *
 * The rail shows the session result captured at page load (`useMe`), settled before the rail
 * renders and not re-read after: only a successful answer shows Connected, and a failed one is
 * labelled as the page-load check it was, not as the current state. The version comes from the same answer, so it names the build that answered.
 */
export function RailFoot({ me }: RailFootProps) {
  if (!me) return <div className="foot">Session check failed at load. Reload the page.</div>;
  // Optional JSON from the server: render it only as a non-empty string, never as whatever arrived.
  const version = typeof me.version === 'string' ? me.version : '';
  return (
    <div className="foot">
      Connected
      {version && (
        <>
          {' · '}
          <span className="mono">v{version}</span>
        </>
      )}
    </div>
  );
}
