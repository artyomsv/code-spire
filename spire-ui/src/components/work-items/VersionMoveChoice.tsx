import RepositoryMoveList from './RepositoryMoveList';
import type { ProfileUser } from './profileVersions';

interface Props {
  users: ProfileUser[];
  version: number;
  isReading: boolean;
  unread: string | null;
  checked: boolean;
  onChange: (checked: boolean) => void;
  isExpanded: boolean;
  onExpand: (isExpanded: boolean) => void;
}

/**
 * Whether the repositories that use the profile move to the version being created, and which those are. Without a
 * complete answer from every repository the box cannot be used: a short list must not look complete.
 */
export default function VersionMoveChoice({ users, version, isReading, unread, checked, onChange, isExpanded, onExpand }: Props) {
  if (!isReading && !unread && users.length === 0) return null;
  return <>
    <label className="field-check"><input type="checkbox" disabled={isReading || unread !== null} checked={checked} onChange={event => onChange(event.target.checked)} />
      <span>Use v{version} in the repositories that use this profile</span></label>
    {isReading ? <p className="factory-note" role="status">Reading which repositories use this profile…</p>
      : unread ? <p className="prov-error">{unread} Saving creates the version only; no repository moves to it.</p>
        : checked ? <RepositoryMoveList users={users} version={version} isExpanded={isExpanded} onExpand={onExpand} />
          : <p className="factory-note">The repositories stay on their current versions.</p>}
  </>;
}
