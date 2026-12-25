import { useEffect, useId, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import type { WorkItemDetail } from '../../api';
import { canAdminister } from '../../auth';
import { useMe } from '../../hooks/useMe';
import { formatCost } from '../../money';
import SettingField from '../SettingField';
import SidePanel from '../SidePanel';
import { LimitRaiseRefused, limitRaiseKey, raiseLimits, readLimitRaise, type LimitNumbers, type LimitRaisePreview, type LimitRef, type LimitUse } from './raiseLimitsApi';
import { LIMITS } from './workJourney';

interface Props {
  item: WorkItemDetail;
  /** Starting an action; the page clears what an earlier action said and numbers this one. */
  started: () => number;
  /** The item changed. `started` is the number this action was given. */
  changed: (notice: string | undefined, started: number) => void;
}

type Limit = keyof LimitNumbers;

const ROWS: readonly Limit[] = ['gateTtlSeconds', 'maxRunsPerItem', 'maxStepsPerPlan', 'maxWallClockSeconds', 'maxCostMillicents', 'maxCallsPerItem'];
/** An approval lifetime is not used up, so it has no count. */
const USED: Partial<Record<Limit, keyof LimitUse>> = {
  maxRunsPerItem: 'runs', maxStepsPerPlan: 'steps', maxWallClockSeconds: 'wallSeconds', maxCostMillicents: 'costMillicents', maxCallsPerItem: 'calls',
};
const MAX_EXTRA_RUNS = 50;
const NOTE_LENGTH = 1000;
/** What is on screen is old; the panel reads it again. After `limit_build_ended` that read is refused with the same reason. */
const STALE = new Set(['limits_changed', 'work_item_changed', 'limit_build_ended']);

/** One of the six numbers as text; the history uses it too. */
export function limitValue(limit: string, value: number): string {
  if (limit === 'maxCostMillicents') return formatCost(value);
  return limit === 'gateTtlSeconds' || limit === 'maxWallClockSeconds' ? `${value} seconds` : String(value);
}

/** The numbers that a raise changed, for the history: "runs per item 15 to 20". */
export function limitChanges(from: LimitNumbers, to: LimitNumbers): string {
  return ROWS.filter(limit => from[limit] !== to[limit])
    .map(limit => `${LIMITS[limit]} ${limitValue(limit, from[limit])} to ${limitValue(limit, to[limit])}`).join(', ');
}

const named = (ref: LimitRef) => `${ref.name} v${ref.version}`;
const capital = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);
const steps = (count: number) => count === 1 ? '1 step' : `${count} steps`;

function usedOf(preview: LimitRaisePreview, limit: Limit): number | null {
  const field = USED[limit];
  return field ? preview.used[field] : null;
}

/** The numbers after the raise, as the server computes them: N more builds are N free builds, and a maximum of 0 stays 0. */
function numbersAfter(preview: LimitRaisePreview, adopt: boolean, builds: number): LimitNumbers {
  const base = adopt ? preview.adopted : preview.now;
  if (builds === 0 || base.maxRunsPerItem === 0) return base;
  return { ...base, maxRunsPerItem: Math.max(base.maxRunsPerItem, preview.used.runs) + builds };
}

/**
 * The limits that would still hold the item. Runs and steps count only where the server named them or a build comes
 * next; a limit missed here is refused by the server with its name.
 */
function stillReached(preview: LimitRaisePreview, after: LimitNumbers): Limit[] {
  return ROWS.filter(limit => {
    const used = usedOf(preview, limit);
    if (used === null || used < after[limit]) return false;
    if (limit === 'maxStepsPerPlan') return preview.limit === limit;
    return limit !== 'maxRunsPerItem' || preview.limit === limit || preview.phase === 'build';
  });
}

function blockedText(limit: Limit, preview: LimitRaisePreview, adopt: boolean): string {
  const start = `${capital(LIMITS[limit])} is ${limit === preview.limit ? '' : 'also '}used up.`;
  if (!adopt && (usedOf(preview, limit) ?? 0) < preview.adopted[limit]) return `${start} Use the limits of the profile above.`;
  if (limit === 'maxRunsPerItem' && preview.now.maxRunsPerItem > 0) return `${start} Add more builds.`;
  return `${start} Raise it in the profile first.`;
}

function adoptLabel(preview: LimitRaisePreview): string {
  const { profiles, ceiling, admitted } = preview;
  const source = profiles.length === 1 ? `the limits of profile ${named(profiles[0])} and ceiling ${named(ceiling)}`
    : `the lowest limits of profiles ${profiles.slice(0, -1).map(named).join(', ')} and ${profiles.slice(-1).map(named).join('')}, and of ceiling ${named(ceiling)}`;
  const same = !admitted || profiles.length === 1 && named(profiles[0]) === named(admitted);
  return `Use ${source}.${same ? '' : ` This item was admitted with ${named(admitted)}.`}`;
}

function subtitle(preview: LimitRaisePreview | undefined): string {
  const limit = ROWS.find(row => row === preview?.limit);
  const used = preview && limit ? usedOf(preview, limit) : null;
  if (!preview || !limit || used === null) return 'This item stopped at a limit.';
  return `This item stopped: ${LIMITS[limit]}, ${limitValue(limit, used)} of ${limitValue(limit, preview.now[limit])} used.`;
}

function successText(phase: string): string {
  if (phase === 'review') return 'Limits raised. The review is read again, and a repair starts if it is still needed.';
  if (phase === 'land') return 'Limits raised. Land waits for your decision.';
  return 'Limits raised. The item goes on.';
}

function keptUntil(instant: string): string {
  const at = new Date(instant);
  return `${at.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', hour12: false })} on ${at.toLocaleDateString(undefined, { day: 'numeric', month: 'short' })}`;
}

function LimitsTable({ preview, after }: { preview: LimitRaisePreview; after: LimitNumbers }) {
  return <div className="prov-scroll"><table className="prov-table" aria-label="Limits">
    <thead><tr><th>Limit</th><th>Used</th><th>Now</th><th>After</th></tr></thead>
    <tbody>{ROWS.map(limit => {
      const used = usedOf(preview, limit);
      return <tr key={limit}>
        <th scope="row">{capital(LIMITS[limit])}</th>
        <td>{used === null ? '—' : limitValue(limit, used)}</td>
        <td>{limitValue(limit, preview.now[limit])}</td>
        <td>{limitValue(limit, after[limit])}{after[limit] !== preview.now[limit] && <> <span className="chip on">changed</span></>}</td>
      </tr>;
    })}</tbody></table></div>;
}

function RaisePanel({ item, started, changed, onClose }: Props & { onClose: () => void }) {
  const query = useQuery({ queryKey: limitRaiseKey(item.id), queryFn: () => readLimitRaise(item.id), staleTime: 0 });
  // A cached answer of an earlier visit is not what the admin confirms: only a read made since the panel opened counts.
  const preview = query.isFetchedAfterMount && query.isSuccess ? query.data : undefined;
  const [adoptChoice, setAdoptChoice] = useState<boolean | null>(null), [typed, setTyped] = useState<string | null>(null);
  const [note, setNote] = useState(''), [busy, setBusy] = useState(false), [error, setError] = useState('');
  const active = useRef(true), sending = useRef(false);
  useEffect(() => { active.current = true; return () => { active.current = false; }; }, []);
  const buildsId = useId();

  const free = preview !== undefined && preview.limit === null;
  const adoptable = preview !== undefined && ROWS.some(limit => preview.adopted[limit] !== preview.now[limit]);
  const runsReached = preview?.limit === 'maxRunsPerItem';
  // More builds cannot free any other limit, so there the profile's numbers are the way on.
  const adopt = free || adoptable && (adoptChoice ?? !runsReached);
  const stepsLeft = preview?.stepsLeft ?? 0;
  const buildsText = typed ?? String(runsReached ? Math.min(MAX_EXTRA_RUNS, Math.max(5, stepsLeft)) : 0);
  const builds = Number(buildsText);
  const buildsValid = buildsText.trim() !== '' && Number.isInteger(builds) && builds >= 0 && builds <= MAX_EXTRA_RUNS;
  const after = preview && numbersAfter(preview, adopt, buildsValid ? builds : 0);
  const blocked = preview && after ? stillReached(preview, after) : [];
  const freeBuilds = preview && after ? Math.max(0, after.maxRunsPerItem - preview.used.runs) : 0;
  const ready = after !== undefined && !query.isFetching && buildsValid && (adopt || builds > 0) && blocked.length === 0 && note.trim() !== '';

  async function submit() {
    if (sending.current || !ready || !preview || !after) return;
    sending.current = true;
    const number = started(); setBusy(true); setError('');
    try {
      await raiseLimits(item, { expectedRevision: preview.revision, adoptLimits: adopt, extraRuns: builds, note: note.trim(), newLimits: after });
      if (active.current) { changed(successText(preview.phase), number); onClose(); }
    } catch (failure) {
      const stale = failure instanceof LimitRaiseRefused && STALE.has(failure.reason);
      if (stale) await query.refetch();
      if (active.current) setError(stale ? 'The numbers changed. Check them again.' : failure instanceof Error ? failure.message : String(failure));
    } finally {
      sending.current = false;
      if (active.current) setBusy(false);
    }
  }

  return <SidePanel title="Raise limits" subtitle={subtitle(preview)} busy={busy} onClose={onClose} wide actions={<>
    <button className="btn" type="button" disabled={busy || !ready} onClick={() => void submit()}>{busy ? 'Raising limits…' : 'Raise limits and continue'}</button>
    <button className="btn-ghost" type="button" disabled={busy} onClick={onClose}>Cancel</button></>}>
    {query.isError ? <>
      <p className="prov-error" role="alert">{query.error.message}</p>
      <div className="prov-actions"><button className="btn-ghost sm" type="button" disabled={query.isFetching} onClick={() => void query.refetch()}>Read again</button></div>
    </> : !preview || !after ? <p className="factory-note" role="status" aria-busy="true">Reading the current limits…</p> : <>
      {/* Only beside an answered read: the server refuses it once the build was ended, and the time does not show that. */}
      {item.limitStop?.buildKeptUntil && <p className="factory-note">The finished build is kept until {keptUntil(item.limitStop.buildKeptUntil)}. After that only Readmit can go on.</p>}
      {free && <p className="factory-note">The limits already allow this item to go on.</p>}
      {!free && adoptable && <label className="field-check">
        <input type="checkbox" checked={adopt} onChange={event => setAdoptChoice(event.target.checked)} />
        <span>{adoptLabel(preview)}</span></label>}
      {!free && !adoptable && <p className="factory-note">The profile and the ceiling give the same limits. To raise them, save a new profile version and select it in the repository&apos;s Factory tab.</p>}
      <SettingField label="More builds for this item only" scope="work item" inputId={buildsId}
        hint="The profile does not change. This may go over the profile and the ceiling.">
        <input id={buildsId} type="number" min={0} max={MAX_EXTRA_RUNS} step={1} value={buildsText} onChange={event => setTyped(event.target.value)} /></SettingField>
      {!buildsValid && <p className="prov-error" role="alert">Type a whole number from 0 to {MAX_EXTRA_RUNS}.</p>}
      {stepsLeft > 0 && <p className="factory-note">The plan has {steps(stepsLeft)} left; each needs at least one build.</p>}
      {buildsValid && freeBuilds < stepsLeft && <p className="factory-note" role="status">
        <span className="chip warn">Warning</span> Only {freeBuilds} {freeBuilds === 1 ? 'build is' : 'builds are'} free for {steps(stepsLeft)}.</p>}
      <LimitsTable preview={preview} after={after} />
      {buildsValid && blocked.map(limit => <p key={limit} className="factory-note" role="status">{blockedText(limit, preview, adopt)}</p>)}
      <SettingField label="Note" scope="raise limits" hint="Required. Why this item may go on; recorded with the item.">
        <textarea aria-label="Note" required maxLength={NOTE_LENGTH} placeholder="Why this item may go on; recorded with the item." value={note} onChange={event => setNote(event.target.value)} /></SettingField>
    </>}
    {error && !query.isError && <p className="prov-error" role="alert">{error}</p>}
  </SidePanel>;
}

/**
 * Raises the limits of an item that stopped at one, and continues it (artyomsv/code-spire#755). The panel stays open
 * when a live update changes the item under it: the server then refuses the old numbers, and the panel reads them again.
 */
export default function RaiseLimits({ item, started, changed }: Props) {
  const { me } = useMe();
  const [open, setOpen] = useState(false);
  if (!canAdminister(me) || !item.limitStop && !open) return null;
  return <div className="work-actions">
    {item.limitStop && <div className="prov-actions"><button className="btn sm" type="button" onClick={() => setOpen(true)}>Raise limits</button></div>}
    {open && <RaisePanel item={item} started={started} changed={changed} onClose={() => setOpen(false)} />}
  </div>;
}
