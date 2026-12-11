import type { Me } from '../auth';

interface RailFootProps {
  /** The session probe's answer: null when `/api/me` could not be read. */
  me: Me | null;
}

/**
 * The rail's last line: whether the orchestrator answered, and which version it runs.
 *
 * The session probe has settled by the time the rail renders; only a successful answer shows
 * Connected. The version comes from the same answer, so it names the build that answered.
 */
export function RailFoot({ me }: RailFootProps) {
  if (!me) return <div className="foot">Not connected</div>;
  return (
    <div className="foot">
      Connected
      {me.version && (
        <>
          {' · '}
          <span className="mono">v{me.version}</span>
        </>
      )}
    </div>
  );
}
