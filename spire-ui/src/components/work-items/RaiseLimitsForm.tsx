import { useId } from 'react';
import type { LimitNumbers, LimitRaisePreview } from './raiseLimitsApi';
import SettingField from '../SettingField';
import { LIMIT_ROWS, MAX_EXTRA_RUNS, limitValue, stepsLeftOf, usedOf } from './raiseLimitsNumbers';
import { NOTHING_TO_ADOPT, adoptLabel, blockedText, capital, keptUntil, stepCount } from './raiseLimitsText';
import type { RaiseForm } from './useLimitRaise';
import { LIMITS } from './workJourney';

const NOTE_LENGTH = 1000;

function LimitsTable({ preview, after }: { preview: LimitRaisePreview; after: LimitNumbers }) {
  return <div className="prov-scroll"><table className="prov-table" aria-label="Limits">
    <thead><tr><th>Limit</th><th>Used</th><th>Now</th><th>After</th></tr></thead>
    <tbody>{LIMIT_ROWS.map(limit => {
      const used = usedOf(preview, limit);
      return <tr key={limit}>
        <th scope="row">{capital(LIMITS[limit])}</th>
        <td>{used === null ? '—' : limitValue(limit, used)}</td>
        <td>{limitValue(limit, preview.now[limit])}</td>
        <td>{limitValue(limit, after[limit])}{after[limit] !== preview.now[limit] && <> <span className="chip on">changed</span></>}</td>
      </tr>;
    })}</tbody></table></div>;
}

function AdoptLimits({ preview, decision, setAdoptChoice }: RaiseForm) {
  if (decision.isFree) return <p className="factory-note">The limits already allow this item to go on.</p>;
  // No profile and no ceiling has the repairs, so a new version of one cannot help when only they are used up.
  if (!decision.canAdopt && preview.limit === 'maxRepairsPerItem' && decision.blocked.every(limit => limit === 'maxRepairsPerItem')) return null;
  if (!decision.canAdopt) return <p className="factory-note">{NOTHING_TO_ADOPT}</p>;
  return <label className="field-check">
    <input type="checkbox" checked={decision.isAdopted} onChange={event => setAdoptChoice(event.target.checked)} />
    <span>{adoptLabel(preview)}</span></label>;
}

function MoreBuilds({ preview, decision, setTypedBuilds }: RaiseForm) {
  const inputId = useId();
  const stepsLeft = stepsLeftOf(preview);
  const { buildsText, hasValidBuilds, freeBuilds } = decision;
  return <>
    <SettingField label={preview.repairs ? 'More repairs for this item only' : 'More builds for this item only'} scope="work item" inputId={inputId}
      hint={preview.repairs ? 'Each item starts with 15 repairs of its pull request. The builds of the plan do not change.'
        : 'The profile does not change. This may go over the profile and the ceiling.'}>
      <input id={inputId} type="number" min={0} max={MAX_EXTRA_RUNS} step={1} value={buildsText} onChange={event => setTypedBuilds(event.target.value)} /></SettingField>
    {!hasValidBuilds && <p className="prov-error" role="alert">Type a whole number from 0 to {MAX_EXTRA_RUNS}.</p>}
    {stepsLeft > 0 && <p className="factory-note">The plan has {stepCount(stepsLeft)} left; each needs at least one build.</p>}
    {hasValidBuilds && freeBuilds < stepsLeft && <p className="factory-note" role="status">
      <span className="chip warn">Warning</span> Only {freeBuilds} {freeBuilds === 1 ? 'build is' : 'builds are'} free for {stepCount(stepsLeft)}.</p>}
  </>;
}

/** What an admin confirms: the source of the numbers, more builds or repairs, every number before and after, and why. */
export default function RaiseLimitsForm({ form, buildKeptUntil }: { form: RaiseForm; buildKeptUntil: string | null | undefined }) {
  const { preview, decision, note, setNote } = form;
  return <>
    {/* Only beside an answered read: the server refuses it once the build was ended, and the time does not show that. */}
    {buildKeptUntil && <p className="factory-note">The finished build is kept until {keptUntil(buildKeptUntil)}. After that only Readmit can go on.</p>}
    <AdoptLimits {...form} />
    <MoreBuilds {...form} />
    <LimitsTable preview={preview} after={decision.after} />
    {decision.hasValidBuilds && decision.blocked.map(limit => <p key={limit} className="factory-note" role="status">{blockedText(limit, preview, decision.after)}</p>)}
    <SettingField label="Note" scope="raise limits" hint="Required. Why this item may go on; recorded with the item.">
      <textarea aria-label="Note" required maxLength={NOTE_LENGTH} placeholder="Why this item may go on; recorded with the item." value={note} onChange={event => setNote(event.target.value)} /></SettingField>
  </>;
}
