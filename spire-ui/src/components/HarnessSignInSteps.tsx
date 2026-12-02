import { Check, Circle, Loader2 } from 'lucide-react';

/** The steps a sign-in passes through, in order. The server stores only the current one. */
const STEPS: ReadonlyArray<{ token: string; text: string }> = [
  { token: 'UNIT_CREATED', text: 'Sign-in unit created' },
  { token: 'PLACED', text: 'Placed on a node' },
  { token: 'SEAL_RUNNING', text: 'Checking the network lock' },
  { token: 'SEAL_PASSED', text: 'Network lock holds' },
  { token: 'TOOL_STARTING', text: 'Starting the sign-in tool (the node may be downloading its image)' },
  { token: 'WAITING_FOR_CODE', text: 'Waiting for the code' },
  { token: 'WAITING_FOR_APPROVAL', text: 'Waiting for you to approve the code' },
  { token: 'COLLECTING', text: 'Saving the seat' },
];

/** "1m 05s" or "12s", from a server time against the browser clock. Null when the time is unknown. */
function elapsed(since: string | null): string | null {
  if (!since) return null;
  const seconds = Math.max(0, Math.floor((Date.now() - new Date(since).getTime()) / 1000));
  if (Number.isNaN(seconds)) return null;
  return seconds < 60 ? `${seconds}s` : `${Math.floor(seconds / 60)}m ${String(seconds % 60).padStart(2, '0')}s`;
}

interface Props {
  step: string | null | undefined;
  stepAt: string | null | undefined;
}

/**
 * Where a sign-in is, as a list. A worker may skip a step (Docker reports only two), so every step
 * before the current one reads as done. The server keeps no time for a finished step, so none is shown.
 */
export default function HarnessSignInSteps({ step, stepAt }: Props) {
  if (!step) {
    return <p className="prov-note" role="status">Waiting for a run worker to take the sign-in</p>;
  }
  const current = STEPS.findIndex(entry => entry.token === step);
  if (current < 0) {
    return <p className="prov-note" role="status">Sign-in step: {step}</p>;
  }
  return (
    <ol role="list" className="prov-note" aria-label="Sign-in progress" style={{ listStyle: 'none', padding: 0 }}>
      {STEPS.map((entry, index) => {
        const state = index < current ? 'done' : index === current ? 'current' : 'later';
        const time = state === 'current' ? elapsed(stepAt ?? null) : null;
        return (
          <li key={entry.token} data-state={state} aria-current={state === 'current' ? 'step' : undefined}
            style={{ display: 'flex', gap: 8, alignItems: 'center', opacity: state === 'later' ? 0.5 : 1 }}>
            {state === 'done' && <Check size={14} aria-hidden="true" />}
            {state === 'current' && (
              <span className="status-icon st-icon-spin" data-testid="step-spinner" style={{ display: 'inline-flex' }}>
                <Loader2 size={14} aria-hidden="true" />
              </span>
            )}
            {state === 'later' && <Circle size={14} aria-hidden="true" />}
            <span>{entry.text}{time ? ` (${time})` : ''}</span>
          </li>
        );
      })}
    </ol>
  );
}
