import { useState } from 'react';
import * as api from './workPolicyApi';
import SettingField from '../SettingField';
import SidePanel from '../SidePanel';
import VersionMoveChoice from './VersionMoveChoice';
import { key } from './policyInput';
import { pickable } from './profileVersions';
import type { ProfileUsage } from './useProfileUsers';
import { useVersionSave } from './useVersionSave';

const bounds = { gateTtlSeconds: 'Approval lifetime (seconds)', maxRunsPerItem: 'Maximum builds of the plan', maxStepsPerPlan: 'Maximum steps per plan',
  maxWallClockSeconds: 'Maximum wall time (seconds)', maxCostMillicents: 'Maximum cost (millicents)', maxCallsPerItem: 'Maximum calls per item' };
const phaseHelp: Record<api.Phase, string> = {
  INTAKE: 'Accept a ticket into the workflow.', SPEC: 'Accept an existing specification reference.', PLAN: 'Accept an existing plan reference.',
  BUILD: 'Run the prepared plan in a sandbox.', VERIFY: 'Production verification is unavailable until M4.',
  DELIVER: 'Publish a branch as a draft or ready pull request.', REVIEW: 'Observe the existing reviewer at the delivered head.', LAND: 'Production landing is unavailable until M4.',
};
const limitHelp: Record<keyof typeof bounds, string> = {
  gateTtlSeconds: 'How long an unanswered approval remains valid; at least one second.',
  maxRunsPerItem: 'Builds of the plan for one item, retries included. Repairs of its pull request do not count here: each item has 15 of them. Zero stops every build, repairs too.',
  maxStepsPerPlan: 'Maximum plan steps, at most 50. Each step needs at least one build, so a plan is also held to the builds of the plan that are left. Zero prevents the builds of a plan.',
  maxWallClockSeconds: 'Time budget in seconds. Zero prevents execution.',
  maxCostMillicents: 'Spend budget: 100,000 millicents = $1. Zero prevents execution.',
  maxCallsPerItem: 'Maximum model calls for one item. Zero prevents execution.',
};

/** The form's own values. The paths stay as they were typed until the save. */
interface Draft { name: string; precedence: number; modes: api.Profile['modes']; limits: api.Limits; paths: string }

const emptyLimits: api.Limits = { gateTtlSeconds: 86400, maxRunsPerItem: 0, maxStepsPerPlan: 0, maxWallClockSeconds: 0, maxCostMillicents: 0, maxCallsPerItem: 0, protectedPaths: [] };
const modesOf = (phase: api.Phase) => phase === 'DELIVER' ? ['off', 'draft_pr', 'pr'] : phase === 'LAND' ? ['off', 'approve', 'auto_if_green'] : ['off', 'approve', 'auto'];

/** A new version starts as a copy of its base, and a new profile with everything off. */
const draftOf = (base?: api.Profile): Draft => ({
  name: base?.name ?? '', precedence: base?.precedence ?? 0, limits: base?.limits ?? emptyLimits, paths: base?.limits.protectedPaths.join('\n') ?? '',
  modes: base?.modes ?? Object.fromEntries(api.phases.map(phase => [phase, 'off'])) as Record<api.Phase, string>,
});

interface FieldsProps { draft: Draft; change: (patch: Partial<Draft>) => void }

function PhaseFields({ draft, change }: FieldsProps) {
  return <><h4 className="field-sep">Phase modes</h4>
    <div className="settings-fields">{api.phases.map(phase => <SettingField key={phase} label={`${phase.toLowerCase()} mode`} scope="phase modes" hint={`Required. ${phaseHelp[phase]}`}>
      <select aria-label={`${phase.toLowerCase()} mode`} required value={draft.modes[phase]} onChange={event => change({ modes: { ...draft.modes, [phase]: event.target.value } })}>
        {modesOf(phase).map(mode => <option key={mode}>{mode}</option>)}
      </select></SettingField>)}</div></>;
}

function LimitFields({ draft, change }: FieldsProps) {
  return <><h4 className="field-sep">Limits</h4>
    <p className="prov-note">A zero maximum stops execution. The built-in CI protected paths always apply.</p>
    <div className="settings-fields">{(Object.keys(bounds) as (keyof typeof bounds)[]).map(field => <SettingField key={field} label={bounds[field]} scope="limits" hint={`Required. ${limitHelp[field]}`}>
      <input aria-label={bounds[field]} required type="number" step={1} min={field === 'gateTtlSeconds' ? 1 : 0} max={field === 'maxStepsPerPlan' ? 50 : undefined}
        value={draft.limits[field]} onChange={event => change({ limits: { ...draft.limits, [field]: Number(event.target.value) } })} /></SettingField>)}</div>
    <SettingField label="Additional protected paths, one per line" scope="limits"
      hint="Optional. Repository-relative path patterns to protect in addition to the built-in CI paths. Leave blank for no additions.">
      <textarea aria-label="Additional protected paths, one per line" value={draft.paths} onChange={event => change({ paths: event.target.value })} /></SettingField></>;
}

function IdentityFields({ draft, change, isFixed }: FieldsProps & { isFixed: boolean }) {
  return <><SettingField label="Profile name" scope="profile" hint="Required. A recognisable name. An existing profile keeps its name across versions.">
    <input aria-label="Profile name" required value={draft.name} readOnly={isFixed} onChange={event => change({ name: event.target.value })} /></SettingField>
    <SettingField label="Precedence" scope="profile" hint="Required. A unique nonnegative number; lower values win when several eligible labels apply. New versions keep the precedence of the profile they extend.">
      <input aria-label="Precedence" required type="number" min={0} step={1} readOnly={isFixed} value={draft.precedence} onChange={event => change({ precedence: Number(event.target.value) })} /></SettingField></>;
}

interface EditorProps {
  profiles: api.Profile[];
  /** The version the panel was opened from, or '' for a new profile. */
  initial: string;
  usage: ProfileUsage;
  saved: (result: api.VersionResult) => void;
  refused: () => void;
  cancelled: () => void;
}

export function ProfileEditor({ profiles, initial, usage, saved, refused, cancelled }: EditorProps) {
  const find = (value: string) => profiles.find(profile => key(profile) === value);
  const base = find(initial);
  const [selected, setSelected] = useState(initial), [draft, setDraft] = useState(() => draftOf(base));
  const existing = find(selected);
  const save = useVersionSave({ profiles, existing, usage, saved, refused });
  const change = (patch: Partial<Draft>) => setDraft(current => ({ ...current, ...patch }));
  function rebase(value: string) { setSelected(value); setDraft(draftOf(find(value))); save.restart(); }
  function submit() {
    const { paths, limits, ...rest } = draft;
    void save.submit({ ...rest, limits: { ...limits, protectedPaths: paths.split('\n').map(path => path.trim()).filter(Boolean) } });
  }
  return <SidePanel title={base ? `New version of ${base.name} v${base.version}` : 'Add profile'} busy={save.busy} onClose={cancelled}
    subtitle={base ? 'A saved version never changes; saving creates the next one' : undefined} actions={<>
    <button className="btn" type="button" disabled={save.busy || save.isBlocked || !draft.name.trim()} onClick={submit}>{save.busy ? 'Saving…' : 'Save as new version'}</button>
    <button className="btn-ghost" type="button" disabled={save.busy} onClick={cancelled}>Cancel</button></>}>
    <p className="prov-note">Off disables a phase, approve waits for an answer, and auto permits it within the limits below.</p>
    <SettingField label="Base profile" scope="profile" hint="Optional. Start fresh, or copy an existing profile as the starting point for its next version. Saved versions never change.">
      <select aria-label="Base profile" value={selected} onChange={event => rebase(event.target.value)}><option value="">New profile</option>
        {pickable(profiles, initial, selected).map(option => <option key={option.value} value={option.value}>{option.label}</option>)}</select></SettingField>
    <IdentityFields draft={draft} change={change} isFixed={!!existing} />
    <PhaseFields draft={draft} change={change} />
    <LimitFields draft={draft} change={change} />
    {existing && <VersionMoveChoice {...save.move} />}
    {save.taken && <p className="factory-note">{save.taken}</p>}
    {save.error && <p className="prov-error" role="alert">{save.error}</p>}
  </SidePanel>;
}
