import { useState } from 'react';
import * as api from './workPolicyApi';
import SidePanel from '../SidePanel';
import RepositoryMoveList, { hasHidden, targetsOf } from './RepositoryMoveList';
import { behind, usersOf } from './profileVersions';
import { useExpandedList } from './useExpandedList';
import { unreadReason, type ProfileUsage } from './useProfileUsers';

interface Props {
  /** The newest version of the profile. */
  profile: api.Profile;
  usage: ProfileUsage;
  cancelled: () => void;
  moved: (result: api.VersionResult) => void;
  /** The server refused: read the policies again, so the list shows what is stored now. */
  refused: () => void;
}

/** Moves the repositories that are still on an older version to the newest one, after showing which they are. */
export default function MoveProfilePanel({ profile, usage, cancelled, moved, refused }: Props) {
  const [busy, setBusy] = useState(false), [error, setError] = useState('');
  const unread = unreadReason(usage);
  const users = behind(usersOf(profile.id, usage.repositories ?? [], usage.policies), profile.version);
  const expansion = useExpandedList(users, profile.version);
  const isReady = !usage.pending && !unread && !hasHidden(users, expansion.isExpanded);
  async function submit() {
    setBusy(true); setError('');
    try { moved(await api.moveToVersion(profile.id, profile.version, targetsOf(users))); }
    catch (failure) { setError(failure instanceof Error ? failure.message : String(failure)); refused(); }
    finally { setBusy(false); }
  }
  return <SidePanel title={`Move to ${profile.name} v${profile.version}`} busy={busy} onClose={cancelled}
    subtitle="Changes which version these repositories use" actions={<>
      <button className="btn" type="button" disabled={busy || !isReady || users.length === 0} onClick={() => void submit()}>
        {busy ? 'Moving…' : 'Move repositories'}</button>
      <button className="btn-ghost" type="button" disabled={busy} onClick={cancelled}>Cancel</button></>}>
    {usage.pending ? <p className="factory-note" role="status">Reading which repositories use this profile…</p>
      : unread ? <p className="prov-error">{unread} The list would not be complete, so nothing can be moved here.</p>
        : users.length === 0 ? <p className="factory-note">No repository is on an older version.</p>
          : <RepositoryMoveList users={users} version={profile.version} {...expansion} />}
    {error && <p className="prov-error" role="alert">{error}</p>}
  </SidePanel>;
}
