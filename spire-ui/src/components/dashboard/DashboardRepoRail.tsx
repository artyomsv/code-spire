import type { DashboardScope, RepositoryUse } from '../../dashboardApi';
import { repositoryNamer, sameScope, scopeParam } from '../../dashboardApi';
import { compactTokens, percent, share } from '../../dashboardFormat';

interface DashboardRepoRailProps {
  repositories: RepositoryUse[];
  scope: DashboardScope | null;
  onPick: (scope: DashboardScope | null) => void;
}

const SHOWN = 12;

/**
 * The repositories that used tokens in the period, largest share first; picking one narrows the whole page to it. On a
 * phone the same buttons are one row that scrolls sideways (CSS only, `.db-rail`).
 */
export default function DashboardRepoRail({ repositories, scope, onPick }: DashboardRepoRailProps) {
  const total = repositories.reduce((sum, r) => sum + r.tokens, 0);
  const shown = repositories.slice(0, SHOWN);
  const top = shown.slice(0, 4);
  const nameOf = repositoryNamer(repositories);
  // A repository picked from the table can rank below the ones listed; its use is still in the full list.
  const pickedBelow = scope ? repositories.find(r => sameScope(scope, r)) : undefined;
  return (
    <nav className="card db-rail" aria-label="Repositories">
      <div className="db-label db-rail-title">Share of tokens</div>
      {top.length > 0 && (
        <div className="db-treemap" aria-hidden="true">
          {top.map(r => (
            <span key={scopeParam(r)} className="db-treemap-box"
              title={`${r.workspace}/${nameOf(r)}: ${percent(share(r.tokens, total))}`}
              style={{ flexGrow: Math.max(r.tokens, 1) }}>{r.slug}</span>
          ))}
        </div>
      )}
      <button type="button" className={scope === null ? 'db-rail-item active' : 'db-rail-item'}
        aria-pressed={scope === null} onClick={() => onPick(null)}>
        <span className="db-rail-name">All repositories</span>
        <span className="mono prov-sub">{compactTokens(total)}</span>
      </button>
      {shown.map(r => {
        const picked = sameScope(scope, r);
        const part = share(r.tokens, total);
        return (
          <button key={scopeParam(r)} type="button" className={picked ? 'db-rail-item active' : 'db-rail-item'}
            aria-pressed={picked} onClick={() => onPick(r)} title={`${r.forgeOrigin ?? ''} ${r.workspace}/${r.slug}`.trim()}>
            <span className="db-rail-row">
              <span className="db-rail-name">{nameOf(r)}</span>
              <span className="mono prov-sub">{percent(part)}</span>
            </span>
            <span className="db-rail-bar"><span style={{ width: `${part * 100}%` }} /></span>
          </button>
        );
      })}
      {scope && !shown.some(r => sameScope(scope, r)) && (
        <button type="button" className="db-rail-item active" aria-pressed="true" onClick={() => onPick(scope)}>
          <span className="db-rail-name">{pickedBelow ? nameOf(pickedBelow) : scope.slug || 'Picked repository'}</span>
          <span className="mono prov-sub">{pickedBelow ? percent(share(pickedBelow.tokens, total)) : 'no tokens'}</span>
        </button>
      )}
      {repositories.length === 0 && <p className="prov-note">No repository used tokens in this period.</p>}
    </nav>
  );
}
