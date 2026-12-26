import type { MoveTarget } from './workPolicyApi';
import type { PinnedUse, ProfileUser } from './profileVersions';

/** More repositories than this wait behind "Show all", so a long list never hides the rest of the panel. */
const SHORT_LIST = 5;

const places = (uses: PinnedUse[]) => [...(uses.some(use => use.ceiling) ? ['ceiling'] : []), ...uses.flatMap(use => use.labels)].join(' · ');

/** What the server is asked to move: each repository with the policy revision the operator saw here. */
export const targetsOf = (users: ProfileUser[]): MoveTarget[] =>
  users.map(({ repositoryId, revision }) => ({ repositoryId, revision }));

/** Whether the list keeps a repository from view. A move may only be confirmed when it does not. */
export const hasHidden = (users: ProfileUser[], isExpanded: boolean) => users.length > SHORT_LIST && !isExpanded;

/** "1 repository" or "2 repositories". */
export const countOf = (repositories: number) => `${repositories} ${repositories === 1 ? 'repository' : 'repositories'}`;

/** The repositories a move changes, one line each: its name, where it uses the profile, and the version change. */
export default function RepositoryMoveList({ users, version, isExpanded, onExpand }: {
  /** Only the repositories that change: those with a use below `version`. */
  users: ProfileUser[];
  version: number;
  /** Held by the panel: it cannot confirm a move while a repository is hidden. */
  isExpanded: boolean;
  onExpand: (isExpanded: boolean) => void;
}) {
  const shown = isExpanded ? users : users.slice(0, SHORT_LIST);
  return <div className="move-list">
    <b>{countOf(users.length)} will change</b>
    <ul aria-label="Repositories that will change">{shown.map(user => {
      const moved = user.uses.filter(use => use.version < version);
      return <li key={user.repositoryId}>
        <span className="mono">{user.repository}</span>
        <span className="move-where">{places(moved)}</span>
        <span className="mono move-change">{moved.map(use => `v${use.version}`).join(', ')} → v{version}</span></li>;
    })}</ul>
    {users.length > SHORT_LIST && <button className="btn-ghost sm" type="button" aria-expanded={isExpanded} onClick={() => onExpand(!isExpanded)}>
      {isExpanded ? `Show the first ${SHORT_LIST}` : `Show all ${users.length}`}</button>}
    {hasHidden(users, isExpanded) && <p className="factory-note" role="status">Show all repositories before you confirm.</p>}
    <p className="factory-note">Open approvals in these repositories must be answered again, and a build that waits to start can be refused.</p>
  </div>;
}
