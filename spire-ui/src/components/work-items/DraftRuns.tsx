import type { WorkItemDetail } from '../../api';
import { RunLink } from './BuildRuns';

const outcomes = new Map([
  ['queued', 'Queued'], ['uncertain', 'Dispatch uncertain'], ['running', 'Running'],
  ['invalid', 'Invalid output'], ['failed', 'Failed'], ['succeeded', 'Succeeded'],
  ['completed', 'Completed'], ['cancelled', 'Cancelled'], ['refused', 'Refused'],
]);

/** The server owns the schedule. Passing the earliest start does not mean another run has started. */
export default function DraftRuns({ item }: { item: WorkItemDetail }) {
  if (!item.draftRetries?.length) return null;
  return <section aria-label="Draft runs">
    {item.draftRetries.map(({ phase, used, limit, attempts, earliestStart }) => {
      const current = item.phase === phase;
      const waiting = current && item.workflowStatus === 'awaiting_input';
      const pending = waiting && item.preparing && item.reason === 'draft_retry_pending';
      const terminal = waiting && !item.preparing && item.reason === 'draft_run_failed';
      const name = phase === 'spec' ? 'Specification' : 'Plan';
      return <details className="work-more" key={phase} open={current}>
        <summary>{name} runs · {used} of {limit} transient retries used</summary>
        {pending && earliestStart && <p className="factory-note" role="status">
          Automatic retry pending. Earliest start <time dateTime={earliestStart}>
            {new Date(earliestStart).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'long' })}
          </time>. The queue can delay the run.
        </p>}
        {terminal && <p className="factory-note">{used >= limit ? 'Retry limit reached.' : 'No automatic retry scheduled.'}
          {' '}An administrator can re-admit the item under current policy or stop it.</p>}
        <ol className="work-history">{attempts.map(({ attemptId, runId, origin, outcome, cause }, index) =>
          <li key={attemptId}>
            <span>{origin === 'transient' ? 'Automatic retry' : origin === 'validation' ? 'Validation retry'
              : index === 0 ? 'Original run' : 'Revision'}</span> · {' '}
            <span>{runId && <><RunLink runId={runId} /> · </>}{outcomes.get(outcome) ?? outcome}
              {cause && <> · <code>{cause}</code></>}</span>
          </li>)}</ol>
      </details>;
    })}
  </section>;
}
