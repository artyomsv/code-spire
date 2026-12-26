import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { SlidersHorizontal } from 'lucide-react';
import { repositoriesKey } from '../repositories/repositoriesApi';
import { invalidateLive, updateLive, upsertBy } from '../../liveCache';
import * as api from './workPolicyApi';
import { PhaseLegend } from './PhaseStrip';
import { ProfileEditor } from './WorkPolicyEditors';
import MoveProfilePanel from './MoveProfilePanel';
import ProfileRows from './ProfileRows';
import { countOf } from './RepositoryMoveList';
import { key } from './policyInput';
import { groupProfiles, usersOf } from './profileVersions';
import { useProfileUsers } from './useProfileUsers';
import { policyKeys } from './workQueries';

/** The one open panel: the editor, started from a version key ('' for a new profile), or the move of one profile. */
type OpenPanel = { kind: 'edit'; initial: string } | { kind: 'move'; profileId: string };

const createdText = ({ profile, moved }: api.VersionResult) =>
  `Profile ${profile.name} v${profile.version} created.${moved.length ? ` ${countOf(moved.length)} moved to it.` : ''}`;
const movedText = ({ profile, moved }: api.VersionResult) => `${countOf(moved.length)} moved to ${profile.name} v${profile.version}.`;

export default function WorkPolicies() {
  const client = useQueryClient();
  const profilesRead = useQuery({ queryKey: policyKeys.profiles(), queryFn: () => api.profiles() });
  const usage = useProfileUsers();
  const data = profilesRead.data && usage.repositories ? { profiles: profilesRead.data, repositories: usage.repositories } : null;
  const readFailure = profilesRead.error ?? usage.error;
  const error = readFailure ? String(readFailure) : '';
  const [panel, setPanel] = useState<OpenPanel | null>(null), [notice, setNotice] = useState('');
  const groups = data ? groupProfiles(data.profiles) : [];
  // The newest version as it is now: a panel opened before a newer one appeared names and moves to that one.
  const moving = panel?.kind === 'move' ? groups.find(group => group.current.id === panel.profileId)?.current : undefined;
  const isLocked = panel?.kind === 'edit' || moving !== undefined;

  const reread = () => { void client.invalidateQueries({ queryKey: policyKeys.all }); };
  /** Reads profiles, repositories and policies again, keeping what is on screen until each answers. */
  function refresh() {
    reread();
    void client.invalidateQueries({ queryKey: repositoriesKey, exact: true });
  }
  function open(next: OpenPanel) { setPanel(next); setNotice(''); }
  /**
   * Puts the answer in the cache, where the Factory tab and the repositories list read it too, unless a newer policy is
   * there already: the answer may be late. Every policy is then read again. A repository that began to use the profile
   * meanwhile was not moved and must show as behind, and writing the answer cancelled any read that was out.
   */
  function applied(result: api.VersionResult, text: string) {
    updateLive<api.Profile[] | undefined>(client, policyKeys.profiles(), current => current && upsertBy(current, result.profile, key));
    for (const { repositoryId, policy } of result.moved) {
      updateLive<api.Policy>(client, policyKeys.policy(repositoryId), current => current && current.revision > policy.revision ? current : policy);
    }
    for (const { id } of usage.repositories ?? []) void invalidateLive(client, policyKeys.policy(id));
    setNotice(text); setPanel(null);
  }

  return <section className="content">
    <div className="card">
      <div className="prov-head"><h2 className="prov-title">Profiles</h2><div className="prov-actions">
        <button className="btn-ghost" type="button" onClick={refresh}>Refresh profiles</button>
        <button className="btn" type="button" disabled={!data || isLocked} onClick={() => open({ kind: 'edit', initial: '' })}>Add profile</button></div></div>
      <p className="prov-note">A profile says which phases run on their own and which wait for you. Repositories pick profiles as their ceiling
        and for their labels in the Factory tab on the Repositories screen. A saved version never changes: saving changes creates the next version.</p>
      {error && <p className="prov-note prov-error" role="alert">{error}</p>}
      {data && usage.failed.length > 0 && <p className="prov-note prov-error">
        {`Used by is not complete: ${usage.failed.join(', ')} could not be read. Choose Refresh profiles to try again.`}</p>}
      {notice && <p className="prov-note" role="status">{notice}</p>}
      {!data ? <p className="prov-note">Loading profiles…</p>
        : data.profiles.length === 0 ? <div className="wh-empty"><div className="wh-empty-icon"><SlidersHorizontal size={22} aria-hidden="true" /></div>
          <div className="wh-empty-title">No profiles yet</div><p className="wh-empty-text">Choose Add profile, or open a repository's Factory tab and use the presets.</p></div>
        : <><div className="prov-scroll"><table className="prov-table" aria-label="Profile versions">
          <thead><tr><th>Profile</th><th>Version</th><th>Pipeline</th><th className="cell-r">Precedence</th><th>Used by</th><th></th></tr></thead>
          <tbody>{groups.map(group => <ProfileRows key={group.current.id} group={group} locked={isLocked}
            users={usersOf(group.current.id, data.repositories, usage.policies)}
            onNewVersion={base => open({ kind: 'edit', initial: key(base) })}
            onMove={() => open({ kind: 'move', profileId: group.current.id })} />)}</tbody></table></div>
          <PhaseLegend /></>}
    </div>

    {data && panel?.kind === 'edit' && <ProfileEditor key={panel.initial} initial={panel.initial} profiles={data.profiles} usage={usage}
      cancelled={() => setPanel(null)} refused={reread} saved={result => applied(result, createdText(result))} />}
    {moving && <MoveProfilePanel profile={moving} usage={usage} cancelled={() => setPanel(null)} refused={reread}
      moved={result => applied(result, movedText(result))} />}
  </section>;
}
