import type { ReactNode } from 'react';
import { ArrowRight, Check, CirclePause, GitPullRequest, Info, Lock, TriangleAlert, X } from 'lucide-react';
import { safeHttpUrl } from '../../render';
import type { ResumeEffect, ResumeOption, ResumePreview } from './resumeApi';

const ICONS = { KEEP: Check, REMOVE: X, NEXT: ArrowRight };
// The words a screen reader hears in place of the icon.
const SIGNS = { KEEP: 'Stays: ', REMOVE: 'Goes away: ', NEXT: 'Next: ' };
const SUBJECTS = { PLAN: 'Specification and plan', STEPS: 'Finished steps', PULL_REQUEST: 'Pull request', NEXT: null };

/** One fact. In the list and the confirmation it names its subject; in the table the row already does. */
export function Effect({ effect, named }: { effect: ResumeEffect; named?: boolean }) {
  const Icon = ICONS[effect.kind];
  const subject = named ? SUBJECTS[effect.aspect] : null;
  return <span className={`resume-effect resume-${effect.kind.toLowerCase()}`}>
    <Icon size={16} aria-hidden="true" />
    <span><span className="sr-only">{SIGNS[effect.kind]}</span>{subject && <strong>{subject}: </strong>}{effect.text}</span>
  </span>;
}

/** What one option does. A server from before the short facts sends only its sentence. */
export function Effects({ option, preview }: { option: ResumeOption; preview: ResumePreview }) {
  return <div className="resume-effects">
    {option.effects ? option.effects.map(effect => <Effect key={effect.aspect} effect={effect} named />) : <p>{option.consequence}</p>}
    <p className="resume-builds"><strong>Builds needed: </strong>{buildsText(option, preview)}</p>
  </div>;
}

/** The cost in words. A fix of a pull request is a build too, but it is charged to the repairs, which have a limit of their own. */
export function buildsText(option: ResumeOption, preview: ResumePreview): string {
  const { immediate, minimum, shortfall } = option.builds;
  if (option.choice === 'CONTINUE' && preview.phase === 'build' && preview.targets.pullRequest)
    return shortfall ? '1 build that uses 1 repair, but no repair is left' : '1 build that uses 1 repair';
  if (minimum == null) return option.choice === 'START_OVER'
    ? `None now. The total is known after planning and must fit the ${preview.runs.remaining} left.` : 'Not known';
  if (minimum === 0) return 'None';
  const total = immediate === minimum ? `${minimum} now` : `${immediate || 'None'} now, at least ${minimum} in total`;
  return shortfall ? `${total}, but only ${preview.runs.remaining} left` : total;
}

export function ResumeStatus({ preview }: { preview: ResumePreview }) {
  const pull = preview.targets.pullRequest;
  const link = pull && safeHttpUrl(pull.url);
  const name = pull && <><GitPullRequest size={16} aria-hidden="true" />Pull request #{pull.number}</>;
  return <div className="resume-status">
    <span className="resume-stopped"><CirclePause size={16} aria-hidden="true" />Stopped during {preview.phase}</span>
    {name && (link ? <a href={link} target="_blank" rel="noreferrer">{name}</a> : <span>{name}</span>)}
    <span>{preview.runs.spent} of {preview.runs.maxRunsPerItem} builds used</span>
    {preview.repairs && <span>{preview.repairs.spent} of {preview.repairs.maximum} repairs used</span>}
  </div>;
}

export function ResumeNotice({ tone, children, alert }: { tone: 'info' | 'warn' | 'error' | 'locked'; children: ReactNode; alert?: boolean }) {
  const Icon = tone === 'info' ? Info : tone === 'locked' ? Lock : TriangleAlert;
  return <div className={`resume-notice resume-tone-${tone}`} role={alert ? 'alert' : undefined}>
    <Icon size={16} aria-hidden="true" /><div>{children}</div>
  </div>;
}

function closeText(state: ResumePreview['closeState']) {
  if (state === 'closed') return 'Closure confirmed. Confirm the reserved choice to finish without another close.';
  if (state === 'uncertain') return 'Closure is unconfirmed. Wait for the original command to end. Verify the factory author, number, branches and head before closing it manually without deleting the branch. Reopen this preview to reconcile.';
  return 'The original target or merge state could not be verified. Leave the request untouched and investigate before retrying.';
}

/** A restart that already asked the forge to close the pull request. It says whether another close can follow. */
export function ReservedNotice({ preview }: { preview: ResumePreview }) {
  const reserved = preview.choices.find(o => o.choice === preview.reservedRestart);
  return reserved ? <ResumeNotice tone="warn"><strong>Reserved restart: {reserved.label}.</strong> {closeText(preview.closeState)}</ResumeNotice> : null;
}

/** The states that change what a person must do before or after the choice. */
export function ResumeNotices({ preview }: { preview: ResumePreview }) {
  const retry = preview.retry && preview.retry.step <= preview.retry.total ? preview.retry : null;
  return <>
    <ReservedNotice preview={preview} />
    {preview.phase === 'land' && <ResumeNotice tone="info">
      <strong>If you continue, you must approve the merge again,</strong> on the dashboard or with the tracker command, even
      under automatic policy. Review and checks must pass on the current head. A human push needs a fresh review and
      passing forge checks. An earlier approval cannot authorize this merge.
    </ResumeNotice>}
    {retry && <ResumeNotice tone="info"><strong>Continue retries step {retry.step} of {retry.total}.</strong>{' '}
      {retry.refusal ? 'No safe starting point confirmed.'
        : retry.checkpointRun ? 'It starts from the saved work of an earlier run.'
          : 'It starts from the prepared base. No checkpoint is needed.'}</ResumeNotice>}
  </>;
}

/** The exact evidence, for a person who wants to check it. */
export function ResumeDetails({ preview, option }: { preview: ResumePreview; option?: ResumeOption }) {
  const { workBranch, configuredBase, preparedBase, preparedCommit, recordedHead, pullRequest } = preview.targets;
  const rows: [string, string][] = [['Now', `Generation ${preview.generation}`]];
  if (pullRequest) rows.push(['Pull request', pullRequest.url]);
  if (preview.retry) {
    rows.push(['Prepared base', `${preparedBase.name} at ${preparedCommit}`], ['Its current tip', preparedBase.head ?? 'unavailable']);
    if (preview.retry.checkpointRun) rows.push(['Checkpoint', preview.retry.checkpointRun]);
  } else {
    if (pullRequest) rows.push(['Target branch', preparedBase.name ?? 'unset']);
    rows.push(['Work branch', `${workBranch.name ?? 'unassigned'} at ${workBranch.head ?? 'no verified head'}`]);
  }
  if (recordedHead && recordedHead !== workBranch.head) rows.push(['Delivered before at', recordedHead]);
  rows.push(['Configured base', `${configuredBase.name ?? 'unset'} at ${configuredBase.head ?? 'an unknown head'}`]);
  for (const choice of option ? [option] : preview.choices)
    rows.push([choice.label, `Generation ${choice.generation}, starts at ${choice.startHead ?? 'an unknown commit'}`]);
  return <details className="resume-details">
    <summary>Branches and commits</summary>
    <dl>{rows.map(([name, value]) => <div key={name}><dt>{name}</dt><dd>{value}</dd></div>)}</dl>
    <p>{preview.costNote}</p>
  </details>;
}
