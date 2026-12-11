import type { Me } from '../auth';

interface RailFootProps {
  /** The session probe's answer: null when `/api/me` could not be read. */
  me: Me | null;
}

/**
 * The rail's last line: whether the orchestrator answered, and which version it runs.
 *
 * The session probe has settled by the time the rail renders, and it runs once (`useMe`): only a
 * successful answer shows Connected, and a failed one is labelled as the page-load check it was, not
 * as the current state. The version comes from the same answer, so it names the build that answered.
 */
export function RailFoot({ me }: RailFootProps) {
  if (!me) return <div className="foot">Session check failed at load</div>;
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
