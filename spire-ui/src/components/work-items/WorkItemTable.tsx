import { Link } from 'react-router';
import WorkItemCost from './WorkItemCost';
import { formatEventTime } from '../../format';
import JourneyStrip, { JourneyLegend } from './JourneyStrip';
import { nextAction, rowReason, shownStatus, type WorkItemRow } from './workJourney';
import { queuePlace } from './workQueue';
import NextActionLinks from './NextActionLinks';
import { WorkflowStatus } from './WorkItems';

interface Props {
  repo: string;
  /** The search of the list, which a decision link keeps. */
  q: string;
  rows: WorkItemRow[];
  /** While a read is in flight the rows stay, and the region says it is being refreshed. */
  busy: boolean;
}

/**
 * The triage table: which ticket, where it stands, why, and the one thing to do about it. The reason
 * is a sentence, not a status code, and the next action sits in the row that needs it.
 */
export default function WorkItemTable({ rows, busy, repo, q }: Props) {
  return <>
    <div className="prov-scroll" aria-busy={busy}>
      <table className="prov-table work-table">
        <thead><tr><th>Ticket</th><th>Where</th><th>Why · next</th><th>Profile</th><th className="cell-r">Cost</th><th className="cell-r">Updated</th></tr></thead>
        <tbody>{rows.map(row => {
          const action = nextAction(row, repo, q);
          return <tr key={row.id}>
            <td>
              <Link className="work-title" to={`/work-items/${encodeURIComponent(row.id)}`}>{row.title ?? row.issueKey}</Link>
              <div className="prov-sub">{row.title ? `${row.issueKey} · ` : ''}{row.repository}</div>
            </td>
            <td><div className="work-where"><JourneyStrip item={row} /><span><WorkflowStatus status={shownStatus(row)} queue={queuePlace(row)} /> <span className="prov-sub">{row.phase}</span></span></div></td>
            <td>
              <div className="work-why">{rowReason(row)}</div>
              {action && <div className="work-next"><NextActionLinks action={action} /></div>}
            </td>
            <td className="mono">{row.profile ? `${row.profile.name} v${row.profile.version}` : '—'}</td>
            <td className="cell-r"><WorkItemCost item={row} /></td>
            <td className="cell-r prov-sub">{formatEventTime(row.updatedAt)}</td>
          </tr>;
        })}</tbody>
      </table>
    </div>
    <JourneyLegend />
  </>;
}
