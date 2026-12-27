import { Link } from 'react-router';
import type { WorkItemRun } from './workItemTypes';
import { runCost } from '../../costDisplay';
import CostText from '../CostText';

/** Includes earlier attempts and runs that never appear in the build dispatch list. */
export default function WorkItemRuns({ runs }: { runs?: WorkItemRun[] }) {
  if (!runs?.length) return null;
  return <details className="work-more" open>
    <summary>Run history</summary>
    <div className="prov-scroll">
      <table className="prov-table" aria-label="Run history">
        <thead><tr><th>Kind</th><th>Run ID</th><th className="cell-r">Cost</th></tr></thead>
        <tbody>{runs.map(run => <tr key={run.runId}>
          <td>{run.kind}</td>
          <td><Link className="mono" to={`/runs/${encodeURIComponent(run.runId)}`}>{run.runId}</Link></td>
          <td className="cell-r"><CostText cost={runCost(run.cost, run.listCost)} /></td>
        </tr>)}</tbody>
      </table>
    </div>
  </details>;
}
