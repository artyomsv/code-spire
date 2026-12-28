import { GitPullRequest } from 'lucide-react';
import { formatEventTime } from '../../format';
import { safeHttpUrl } from '../../render';
import type { StepItem } from './StepEvidence';
import { checksWords, isOldRead, standingOf } from './pullRequestWords';
import { plural } from './roundWords';
import type { PullRequestState } from './workItemDetailTypes';

function Facts({ read, isOpen }: { read: PullRequestState; isOpen: boolean }) {
  const { size, checks } = read;
  return <dl className="kv kv-meta">
    <dt>Branches</dt><dd className="pr-branches">{read.headBranch} into {read.baseBranch}</dd>
    {size && <><dt>Size</dt><dd>+{size.additions} −{size.deletions} in {plural(size.changedFiles, 'file')}, {plural(size.commits, 'commit')}</dd></>}
    {size?.openedAt && <><dt>Opened</dt><dd>{formatEventTime(size.openedAt)}</dd></>}
    {isOpen && checks && <><dt>Checks</dt><dd>{checksWords(checks)}</dd></>}
    {isOpen && read.conflict !== null && <><dt>Conflict</dt><dd>{read.conflict ? `Conflicts with ${read.baseBranch}` : 'None'}</dd></>}
  </dl>;
}

/** The pull request of this attempt as the server read it last. It is there also while a later build of it runs. */
export default function PullRequestCard({ item, pullRequest }: { item: StepItem; pullRequest: { number: number; url: string } }) {
  const read = item.pullRequestState;
  const standing = standingOf(item);
  const url = safeHttpUrl(pullRequest.url);
  return <section className="pr-card" aria-label={`Pull request #${pullRequest.number}`}>
    <div className="pr-head">
      <GitPullRequest size={16} aria-hidden="true" />
      <b>Pull request #{pullRequest.number}</b>
      {standing && <span className={`pill ${standing.pill}`}><span className="glyph" aria-hidden="true"></span>{standing.label}</span>}
      {url && <a href={url} target="_blank" rel="noreferrer">Open pull request</a>}
    </div>
    {read && <Facts read={read} isOpen={standing?.isOpen === true} />}
    {read && standing?.isOpen && <p className="prov-sub">Read {formatEventTime(read.readAt)}.{isOldRead(read.readAt, Date.now()) && ' These facts can be old.'}</p>}
    {standing?.label === 'Closed' && <p className="prov-sub">Spire does not read a closed pull request again. If a person opened it again, this page does not show it.</p>}
  </section>;
}
