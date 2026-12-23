import { Link, useParams } from 'react-router';
import { useRunDetail } from '../hooks/useRunDetail';
import RunCard, { RunFields } from './RunCard';
import RunPhases from './RunPhases';
import RunRuntimeCard from './RunRuntimeCard';
import RunSpendCard from './RunSpendCard';
import RunDefinitionCard from './RunDefinitionCard';
import RunTaskCard from './RunTaskCard';
import RunEventStream from './RunEventStream';
import RunSitesCard from './RunSitesCard';
import { keptIn } from './runKeptIn';
import { runRefusal } from './runRefusals';
import { ProposalCell, isRunUnfinished, runStatusLabel, runStatusPill, shortRunId } from './Runs';

export default function RunDetail() {
  const splat = useParams()['*'] ?? '';
  // React Router decodes path segments, including the encoded id from the list, for useParams.
  // Decoding that value again would corrupt a legitimate literal %41 in an id.
  return <RunDetailPage key={splat} runId={splat} />;
}

function RunDetailPage({ runId }: { runId: string }) {
  const { run, loading, error } = useRunDetail(runId);
  const refusal = run && runRefusal(run.failureCause, run.failureDetail);
  return <div className="content">
    <nav className="run-breadcrumb" aria-label="Breadcrumb"><Link to="/runs">Runs</Link> / {shortRunId(runId)}</nav>
    {error && <p role="alert">{error}</p>}
    {loading && <p className="prov-sub">Loading run…</p>}
    {!loading && !error && !run && <p>No such run</p>}
    {run && <>
      <header className="run-heading">
        <h2 className="mono">{run.runId}</h2>
        <div className="run-heading-meta">
          <span className={`pill ${runStatusPill(run.status)}`}><span className="glyph" />{runStatusLabel(run.status)}</span>
          <span className="run-delivery">{run.prUrl || run.prError ? <ProposalCell run={run} /> : run.pushedRef ?? 'No delivery recorded'}</span>
        </div>
        <p className="prov-sub">{run.harness} · {run.workspace}/{run.slug} · {run.model}</p>
      </header>
      <div className="run-detail-grid">
        <div className="run-main">
          <RunPhases run={run} />
          {run.publication && <RunCard title="Build checkpoint">
            <p><Link to={`/work-items/${encodeURIComponent(run.publication.workItemId)}`}>Work item</Link></p>
            {run.publication.stepIndex != null && run.publication.stepTotal != null
              && <p>Plan step {run.publication.stepIndex + 1} of {run.publication.stepTotal}</p>}
            {run.status === 'awaiting_delivery' && <p>Build complete. Compute has stopped; the workspace is retained while the work item waits for delivery permission.</p>}
            <RunFields rows={[
              ['Checkpoint', run.publication.checkpointHead],
              ['Kept in when finished', keptIn(run.publication.heldIn, run.publication.heldWhy)],
              ['Active compute', run.publication.activeWallSeconds == null ? null : `${run.publication.activeWallSeconds} seconds`],
            ]} />
          </RunCard>}
          <RunEventStream runId={runId} />
          {!isRunUnfinished(run.status) && <RunSitesCard runId={runId} />}
          {run.status === 'push_gate_refused' && <RunCard title="Blocked paths">
            <ul>{run.blocked.map((change, index) => <li key={`${change.path}-${index}`}>
              <code>{change.path}</code> <span className="prov-sub">{change.kind}</span>
            </li>)}</ul>
          </RunCard>}
          {run.status === 'failed' && <RunCard title="Failure">
            <p>{run.failureCause ?? 'Unknown cause'}</p>{refusal && <p>{refusal}</p>}<p className="run-task">{run.failureDetail ?? 'not recorded'}</p>
          </RunCard>}
        </div>
        <aside className="run-sidebar">
          <RunRuntimeCard run={run} /><RunSpendCard run={run} /><RunDefinitionCard run={run} />
          <RunTaskCard key={run.taskSummary} summary={run.taskSummary} />
        </aside>
      </div>
    </>}
  </div>;
}
