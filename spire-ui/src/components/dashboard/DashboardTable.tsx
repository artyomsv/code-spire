import { Link } from 'react-router';
import { apiCost, seatCost } from '../../costDisplay';
import type { DashboardScope, Money as MoneyUse, PullRequestUse, RepositoryUse } from '../../dashboardApi';
import { repositoryNamer, scopeParam } from '../../dashboardApi';
import { compactTokens, largest } from '../../dashboardFormat';
import CostText from '../CostText';

const VERDICT: Record<string, { label: string; tone: string }> = {
  APPROVE: { label: 'Approve', tone: 'chip ok' },
  REQUEST_CHANGES: { label: 'Request changes', tone: 'chip danger' },
  COMMENT: { label: 'Comment', tone: 'chip' },
};

/**
 * Spent money, with a seat's API price in blue under it, so the column is as wide as one price; an unpriced call makes
 * either unknown or partial.
 */
function Money({ use }: { use: MoneyUse }) {
  const hasSeat = use.listMillicents > 0 || use.unlisted > 0;
  return (
    <span className="db-money">
      <CostText cost={apiCost(use.apiMillicents, use.unpriced)} />
      {hasSeat && <span className="db-money-seat"><CostText cost={seatCost(use.listMillicents, use.unlisted)} /></span>}
    </span>
  );
}

/** A review page's address, each part encoded: a GitLab slug may hold `/`. */
const reviewPath = (scope: DashboardScope, prId: number): string =>
  `/r/${encodeURIComponent(scope.workspace)}/${encodeURIComponent(scope.slug)}/${prId}`;

interface TokenCellProps {
  tokens: number;
  maxTokens: number;
  /** The longest count in the table, in characters: every count takes it, so the bars share one track. */
  countChars: number;
}

/** A bar against the largest row and the count, in a div: a td set to flex stops being a table cell. */
function TokenCell({ tokens, maxTokens, countChars }: TokenCellProps) {
  return (
    <td>
      <div className="db-token-cell">
        <span className="db-rail-bar"><span style={{ width: `${(tokens / maxTokens) * 100}%` }} /></span>
        <span className="mono" style={{ width: `${countChars}ch` }}>{compactTokens(tokens)}</span>
      </div>
    </td>
  );
}

function RepositoryTable({ repositories, onPick }: { repositories: RepositoryUse[]; onPick: (r: DashboardScope) => void }) {
  const maxTokens = largest(repositories.map(r => r.tokens), 1);
  const countChars = Math.max(...repositories.map(r => compactTokens(r.tokens).length));
  const nameOf = repositoryNamer(repositories);
  return (
    <table className="prov-table db-repo-table">
      <thead>
        <tr><th scope="col">Repository</th><th scope="col" className="cell-r db-fit">Reviews</th>
          <th scope="col" className="cell-r db-fit">Rounds</th><th scope="col">Tokens</th>
          <th scope="col" className="cell-r db-fit">Cost</th></tr>
      </thead>
      <tbody>
        {repositories.map(r => (
          <tr key={scopeParam(r)}>
            <td><button type="button" className="db-linkbtn" onClick={() => onPick(r)} title={r.forgeOrigin ?? undefined}>
              {r.workspace}/{nameOf(r)}</button></td>
            <td className="mono cell-r db-fit">{r.reviews}</td>
            <td className="mono cell-r db-fit">{r.rounds}</td>
            <TokenCell tokens={r.tokens} maxTokens={maxTokens} countChars={countChars} />
            <td className="mono cell-r db-fit"><Money use={r} /></td>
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
          <th scope="col">Tokens</th><th scope="col" className="cell-r db-fit">Cost</th></tr>
      </thead>
      <tbody>
        {pullRequests.map(p => {
          const verdict = p.verdict ? VERDICT[p.verdict] : undefined;
          return (
            <tr key={p.reviewId}>
              <td className="db-pr-title">
                <Link to={reviewPath(scope, p.prId)}>#{p.prId}</Link> {p.title}
              </td>
              <td><span className="db-dots" role="img" aria-label={`${p.rounds} rounds`}>
                {Array.from({ length: Math.min(p.rounds, 8) }, (_, i) => <i key={i} />)}
                {p.rounds > 8 && <span className="mono prov-sub">+{p.rounds - 8}</span>}
              </span></td>
              <td>{verdict ? <span className={verdict.tone}>{verdict.label}</span> : <span className="prov-sub">{p.status}</span>}</td>
              <td className="mono">{compactTokens(p.tokens)}</td>
              <td className="mono cell-r db-fit"><Money use={p} /></td>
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
