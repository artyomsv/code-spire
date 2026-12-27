import { useState } from 'react';
import { ChevronDown, ChevronRight } from 'lucide-react';
import type { Profile } from './workPolicyApi';
import PhaseStrip from './PhaseStrip';
import { key } from './policyInput';
import { behind, type PinnedUse, type ProfileGroup, type ProfileUser } from './profileVersions';

interface Props {
  group: ProfileGroup;
  users: ProfileUser[];
  /** A panel is open, so no other one may be opened. */
  locked: boolean;
  onNewVersion: (base: Profile) => void;
  onMove: () => void;
}

const placesOf = (uses: PinnedUse[]) => [uses.some(use => use.ceiling) && 'ceiling',
  ...uses.flatMap(use => use.labels.map(label => `label ${label}`))].filter(Boolean).join(' · ');

/** The repositories that use a profile. One with a use below `current` says which version it is still on. */
function UsedBy({ users, current }: { users: ProfileUser[]; current?: number }) {
  if (users.length === 0) return <span className="prov-none">—</span>;
  return <>{users.map(user => {
    const old = current === undefined ? [] : user.uses.filter(use => use.version < current);
    return <div key={user.repositoryId}>
      <span className="mono nowrap">{user.repository}</span>
      <div className="prov-sub">{placesOf(user.uses)}</div>
      {old.length > 0 && <div className="prov-sub profile-behind">still on {old.map(use => `v${use.version}`).join(', ')}</div>}</div>;
  })}</>;
}

/** One profile: a row for its newest version, and on demand one row for each version before it. */
export default function ProfileRows({ group: { current, older }, users, locked, onNewVersion, onMove }: Props) {
  const [open, setOpen] = useState(false);
  const Chevron = open ? ChevronDown : ChevronRight;
  const newVersion = (profile: Profile) => <button className="btn-ghost" type="button" disabled={locked}
    aria-label={`New version of ${profile.name} v${profile.version}`} onClick={() => onNewVersion(profile)}>New version</button>;
  const count = `${older.length} older version${older.length === 1 ? '' : 's'}`;
  return <>
    <tr>
      <td className="prov-name mono nowrap">{current.name}
        {older.length > 0 && <button className="profile-toggle" type="button" aria-expanded={open}
          aria-label={`${count} of ${current.name}`} onClick={() => setOpen(value => !value)}>
          <Chevron size={13} aria-hidden="true" />{count}</button>}</td>
      <td className="mono nowrap">v{current.version}</td>
      <td><PhaseStrip modes={current.modes} /></td>
      <td className="cell-r tnum">{current.precedence}</td>
      <td><UsedBy users={users} current={current.version} /></td>
      <td className="cell-r"><div className="prov-actions">
        {behind(users, current.version).length > 0 && <button className="btn-ghost" type="button" disabled={locked}
          aria-label={`Move to v${current.version} of ${current.name}`} onClick={onMove}>Move to v{current.version}</button>}
        {newVersion(current)}</div></td>
    </tr>
    {open && older.map(profile => <tr key={key(profile)} className="profile-older">
      <td className="prov-sub">older version</td>
      <td className="mono nowrap">v{profile.version}</td>
      <td><PhaseStrip modes={profile.modes} /></td>
      <td className="cell-r tnum">{profile.precedence}</td>
      <td><UsedBy users={users.map(user => ({ ...user, uses: user.uses.filter(use => use.version === profile.version) }))
        .filter(user => user.uses.length > 0)} /></td>
      <td className="cell-r">{newVersion(profile)}</td>
    </tr>)}
  </>;
}
