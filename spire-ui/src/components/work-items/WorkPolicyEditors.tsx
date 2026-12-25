import { useState } from 'react';
import * as api from './workPolicyApi';
import SettingField from '../SettingField';
import SidePanel from '../SidePanel';
import RepositoryMoveList, { targetsOf } from './RepositoryMoveList';
import { key } from './policyInput';
import { behind, pickable, usersOf, type ProfileUser } from './profileVersions';
import { unreadReason, type ProfileUsage } from './useProfileUsers';

const bounds = { gateTtlSeconds: 'Approval lifetime (seconds)', maxRunsPerItem: 'Maximum runs per item', maxStepsPerPlan: 'Maximum steps per plan',
  maxWallClockSeconds: 'Maximum wall time (seconds)', maxCostMillicents: 'Maximum cost (millicents)', maxCallsPerItem: 'Maximum calls per item' };
const phaseHelp: Record<api.Phase, string> = {
  INTAKE: 'Accept a ticket into the workflow.', SPEC: 'Accept an existing specification reference.', PLAN: 'Accept an existing plan reference.',
  BUILD: 'Run the prepared plan in a sandbox.', VERIFY: 'Production verification is unavailable until M4.',
  DELIVER: 'Publish a branch as a draft or ready pull request.', REVIEW: 'Observe the existing reviewer at the delivered head.', LAND: 'Production landing is unavailable until M4.',
};
const limitHelp: Record<keyof typeof bounds, string> = {
  gateTtlSeconds: 'How long an unanswered approval remains valid; at least one second.',
  maxRunsPerItem: 'Total run attempts allowed for one item. Zero prevents runs.',
  maxStepsPerPlan: 'Maximum plan steps, at most 50. Each step needs at least one run, so a plan is also held to the runs left. Zero prevents execution.',
  maxWallClockSeconds: 'Time budget in seconds. Zero prevents execution.',
  maxCostMillicents: 'Spend budget: 100,000 millicents = $1. Zero prevents execution.',
  maxCallsPerItem: 'Maximum model calls for one item. Zero prevents execution.',
};

/**
 * Whether the repositories that use the profile move to the version being created, and which those are. Without a
 * complete answer from every repository the box cannot be used: a short list must not look complete.
 */
function MoveChoice({ users, version, isReading, unread, checked, onChange }: {
  users: ProfileUser[]; version: number; isReading: boolean; unread: string | null; checked: boolean; onChange: (checked: boolean) => void;
}) {
  if (!isReading && !unread && users.length === 0) return null;
  return <>
    <label className="field-check"><input type="checkbox" disabled={isReading || unread !== null} checked={checked} onChange={event => onChange(event.target.checked)} />
      <span>Use v{version} in the repositories that use this profile</span></label>
    {isReading ? <p className="factory-note" role="status">Reading which repositories use this profile…</p>
      : unread ? <p className="prov-error">{unread} Saving creates the version only; no repository moves to it.</p>
        : checked ? <RepositoryMoveList users={users} version={version} />
          : <p className="factory-note">The repositories stay on their current versions.</p>}
  </>;
}

interface EditorProps {
  profiles: api.Profile[];
  /** The version the panel was opened from, or '' for a new profile. */
  initial: string;
  usage: ProfileUsage;
  saved: (result: api.VersionResult) => void;
  /** The save failed: read the profiles and policies again, so the list shows what is stored now. */
  refused: () => void;
  cancelled: () => void;
}

export function ProfileEditor({ profiles, initial, usage, saved, refused, cancelled }: EditorProps) {
  const base = profiles.find(profile => key(profile) === initial);
  const [selected, setSelected] = useState(initial);
  const [name, setName] = useState(base?.name ?? ''), [precedence, setPrecedence] = useState(base?.precedence ?? 0);
  const emptyModes = Object.fromEntries(api.phases.map(phase => [phase, 'off'])) as Record<api.Phase, string>;
  const emptyLimits: api.Limits = { gateTtlSeconds: 86400, maxRunsPerItem: 0, maxStepsPerPlan: 0, maxWallClockSeconds: 0, maxCostMillicents: 0, maxCallsPerItem: 0, protectedPaths: [] };
  const [modes, setModes] = useState(base?.modes ?? emptyModes);
  const [limits, setLimits] = useState<api.Limits>(base?.limits ?? emptyLimits);
  const [paths, setPaths] = useState(base?.limits.protectedPaths.join('\n') ?? ''), [busy, setBusy] = useState(false), [error, setError] = useState('');
  const existing = profiles.find(profile => key(profile) === selected);
  const [wantsMove, setWantsMove] = useState(true);
  const [attempted, setAttempted] = useState<number>();
  const next = existing ? Math.max(...profiles.filter(profile => profile.id === existing.id).map(profile => profile.version)) + 1 : 1;
  // A retry keeps the number of the first try. When that save did reach the server, or somebody else took the number,
  // the server refuses it; counting on from the re-read profiles would create one more version instead.
  const version = attempted ?? next;
  const users = existing ? behind(usersOf(existing.id, usage.repositories ?? [], usage.policies), version) : [];
  const unread = unreadReason(usage), isReading = !!existing && usage.pending, isMoving = wantsMove && !unread;
  async function submit() {
    setBusy(true); setError(''); setAttempted(version);
    // Saved as a version only: the re-read after a refusal must not tick the box again by itself.
    if (existing && unread) setWantsMove(false);
    try {
      const profile: api.Profile = { id: existing?.id ?? crypto.randomUUID(), name, precedence, version,
        modes, limits: { ...limits, protectedPaths: paths.split('\n').map(path => path.trim()).filter(Boolean) } };
      saved(existing ? await api.createVersion(profile, isMoving ? targetsOf(users) : []) : { profile: await api.saveProfile(profile), moved: [] });
    } catch (failure) { setError(failure instanceof Error ? failure.message : String(failure)); refused(); } finally { setBusy(false); }
  }
  return <SidePanel title={base ? `New version of ${base.name} v${base.version}` : 'Add profile'} busy={busy} onClose={cancelled}
    subtitle={base ? 'A saved version never changes; saving creates the next one' : undefined} actions={<>
    <button className="btn" type="button" disabled={busy || isReading || !name.trim()} onClick={() => void submit()}>{busy ? 'Saving…' : 'Save as new version'}</button>
    <button className="btn-ghost" type="button" disabled={busy} onClick={cancelled}>Cancel</button></>}>
    <p className="prov-note">Off disables a phase, approve waits for an answer, and auto permits it within the limits below.</p>
    <SettingField label="Base profile" scope="profile" hint="Optional. Start fresh, or copy an existing profile as the starting point for its next version. Saved versions never change.">
      <select aria-label="Base profile" value={selected} onChange={event => {
        const value = profiles.find(profile => key(profile) === event.target.value); setSelected(event.target.value); setAttempted(undefined);
        setName(value?.name ?? ''); setPrecedence(value?.precedence ?? 0);
        setModes(value?.modes ?? emptyModes); setLimits(value?.limits ?? emptyLimits); setPaths(value?.limits.protectedPaths.join('\n') ?? '');
      }}><option value="">New profile</option>{pickable(profiles, initial, selected).map(option =>
        <option key={option.value} value={option.value}>{option.label}</option>)}</select></SettingField>
    <SettingField label="Profile name" scope="profile" hint="Required. A recognisable name. An existing profile keeps its name across versions.">
      <input aria-label="Profile name" required value={name} readOnly={!!existing} onChange={event => setName(event.target.value)} /></SettingField>
    <SettingField label="Precedence" scope="profile" hint="Required. A unique nonnegative number; lower values win when several eligible labels apply. New versions keep the precedence of the profile they extend.">
      <input aria-label="Precedence" required type="number" min={0} step={1} readOnly={!!existing} value={precedence} onChange={event => setPrecedence(Number(event.target.value))} /></SettingField>
    <h4 className="field-sep">Phase modes</h4>
    <div className="settings-fields">{api.phases.map(phase => <SettingField key={phase} label={`${phase.toLowerCase()} mode`} scope="phase modes" hint={`Required. ${phaseHelp[phase]}`}>
      <select aria-label={`${phase.toLowerCase()} mode`} required value={modes[phase]} onChange={event => setModes(value => ({ ...value, [phase]: event.target.value }))}>
        {(phase === 'DELIVER' ? ['off', 'draft_pr', 'pr'] : phase === 'LAND' ? ['off', 'approve', 'auto_if_green'] : ['off', 'approve', 'auto']).map(mode => <option key={mode}>{mode}</option>)}
      </select></SettingField>)}</div>
    <h4 className="field-sep">Limits</h4>
    <p className="prov-note">A zero maximum stops execution. The built-in CI protected paths always apply.</p>
    <div className="settings-fields">{Object.entries(bounds).map(([field, label]) => <SettingField key={field} label={label} scope="limits" hint={`Required. ${limitHelp[field as keyof typeof bounds]}`}>
      <input aria-label={label} required type="number" step={1} min={field === 'gateTtlSeconds' ? 1 : 0} max={field === 'maxStepsPerPlan' ? 50 : undefined}
        value={limits[field as keyof typeof bounds]} onChange={event => setLimits(value => ({ ...value, [field]: Number(event.target.value) }))} /></SettingField>)}</div>
    <SettingField label="Additional protected paths, one per line" scope="limits"
      hint="Optional. Repository-relative path patterns to protect in addition to the built-in CI paths. Leave blank for no additions.">
      <textarea aria-label="Additional protected paths, one per line" value={paths} onChange={event => setPaths(event.target.value)} /></SettingField>
    {existing && <MoveChoice users={users} version={version} isReading={isReading} unread={unread} checked={isMoving} onChange={setWantsMove} />}
    {existing && next > version && <p className="factory-note">{`v${version} exists now. Close this panel to see it before you create another version.`}</p>}
    {error && <p className="prov-error" role="alert">{error}</p>}
  </SidePanel>;
}
