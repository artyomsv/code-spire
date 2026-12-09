import { Link } from 'react-router';
import type { DashboardScope, PullRequestUse, RepositoryUse } from '../../dashboardApi';
import { scopeParam } from '../../dashboardApi';
import { compactTokens } from '../../dashboardFormat';
import { formatCost } from '../../money';

const VERDICT: Record<string, { label: string; tone: string }> = {
  APPROVE: { label: 'Approve', tone: 'chip ok' },
  REQUEST_CHANGES: { label: 'Request changes', tone: 'chip danger' },
  COMMENT: { label: 'Comment', tone: 'chip' },
};

/** Spent money plain, a seat's API price in blue beside it; a dash when there is neither. */
function Money({ api, list }: { api: number; list: number }) {
  return (
    <>
      <span>{formatCost(api)}</span>
      {list > 0 && <span className="cost cost-seat" title="API price of seat tokens; not spent"> · {formatCost(list)}</span>}
    </>
  );
}

function RepositoryTable({ repositories, onPick }: { repositories: RepositoryUse[]; onPick: (r: DashboardScope) => void }) {
  const most = Math.max(1, ...repositories.map(r => r.tokens));
  return (
    <table className="prov-table">
      <thead>
        <tr><th scope="col">Repository</th><th scope="col">Reviews</th><th scope="col">Rounds</th>
          <th scope="col">Tokens</th><th scope="col">Cost</th></tr>
      </thead>
      <tbody>
        {repositories.map(r => (
          <tr key={scopeParam(r)}>
            <td><button type="button" className="db-linkbtn" onClick={() => onPick(r)}>{r.workspace}/{r.slug}</button></td>
            <td className="mono">{r.reviews}</td>
            <td className="mono">{r.rounds}</td>
            <td className="db-token-cell">
              <span className="db-rail-bar"><span style={{ width: `${(r.tokens / most) * 100}%` }} /></span>
              <span className="mono">{compactTokens(r.tokens)}</span>
            </td>
            <td className="mono nowrap"><Money api={r.apiMillicents} list={r.listMillicents} /></td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

function PullRequestTable({ scope, pullRequests }: { scope: DashboardScope; pullRequests: PullRequestUse[] }) {
  return (
    <table className="prov-table">
      <thead>
        <tr><th scope="col">Pull request</th><th scope="col">Rounds</th><th scope="col">Verdict</th>
          <th scope="col">Tokens</th><th scope="col">Cost</th></tr>
      </thead>
      <tbody>
        {pullRequests.map(p => {
          const verdict = p.verdict ? VERDICT[p.verdict] : undefined;
          return (
            <tr key={p.reviewId}>
              <td className="db-pr-title">
                <Link to={`/r/${scope.workspace}/${scope.slug}/${p.prId}`}>#{p.prId}</Link> {p.title}
              </td>
              <td><span className="db-dots" role="img" aria-label={`${p.rounds} rounds`}>
                {Array.from({ length: Math.min(p.rounds, 8) }, (_, i) => <i key={i} />)}
                {p.rounds > 8 && <span className="mono prov-sub">+{p.rounds - 8}</span>}
              </span></td>
              <td>{verdict ? <span className={verdict.tone}>{verdict.label}</span> : <span className="prov-sub">{p.status}</span>}</td>
              <td className="mono">{compactTokens(p.tokens)}</td>
              <td className="mono nowrap"><Money api={p.apiMillicents} list={p.listMillicents} /></td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}

interface DashboardTableProps {
  scope: DashboardScope | null;
  repositories: RepositoryUse[];
  pullRequests: PullRequestUse[];
  onPick: (r: DashboardScope) => void;
}

/** The whole deployment lists its repositories; one repository lists its pull requests. */
export default function DashboardTable({ scope, repositories, pullRequests, onPick }: DashboardTableProps) {
  const rows = scope ? pullRequests.length : repositories.length;
  return (
    <div className="card db-card">
      <h2 className="db-h2">{scope ? `Pull requests in ${scope.workspace}/${scope.slug}` : 'Repositories'}</h2>
      {rows === 0 && <p className="prov-note">Nothing was reviewed in this period.</p>}
      {rows > 0 && (
        <div className="prov-scroll">
          {scope
            ? <PullRequestTable scope={scope} pullRequests={pullRequests} />
            : <RepositoryTable repositories={repositories} onPick={onPick} />}
        </div>
      )}
    </div>
  );
}
