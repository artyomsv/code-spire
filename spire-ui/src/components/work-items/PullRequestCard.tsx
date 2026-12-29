import type { ReactNode } from 'react';
import { ArrowRight, Check, ExternalLink, GitMerge, GitPullRequest, GitPullRequestClosed, GitPullRequestDraft, TriangleAlert } from 'lucide-react';
import { formatShortTime } from '../../format';
import { safeHttpUrl } from '../../render';
import type { StepItem } from './StepEvidence';
import PullRequestReadTime from './PullRequestReadTime';
import SoftPill from './SoftPill';
import { checkParts, checksWords, standingOf, type Standing } from './pullRequestWords';
import { plural } from './roundWords';
import type { PullRequestState } from './workItemDetailTypes';

const ICONS = { Open: GitPullRequest, Draft: GitPullRequestDraft, Merged: GitMerge, Closed: GitPullRequestClosed };

function Branches({ read, isOpen }: { read: PullRequestState; isOpen: boolean }) {
  return <p className="pr-branches">
    <code className="pr-branch" title={read.headBranch}>{read.headBranch}</code>
    <ArrowRight size={14} role="img" aria-label="into" />
    <code className="pr-branch" title={read.baseBranch}>{read.baseBranch}</code>
    {isOpen && read.conflict === false && <span className="pr-clear"><Check size={14} aria-hidden="true" /> no conflicts</span>}
    {isOpen && read.conflict && <span className="pr-conflict"><TriangleAlert size={14} aria-hidden="true" /> conflicts with {read.baseBranch}</span>}
  </p>;
}

function Fact({ name, children }: { name: string; children: ReactNode }) {
  return <div><dt>{name}</dt><dd>{children}</dd></div>;
}

function Facts({ item, read, standing }: { item: StepItem; read: PullRequestState; standing: Standing | null }) {
  const { size } = read;
  const isMerged = standing?.label === 'Merged';
  // The item's own time is when Spire recorded the merge, which can be later than the merge.
  const recorded = item.progress?.execution?.landing?.landedAt;
  return <dl className="pr-facts">
    {isMerged && read.mergedAt && <Fact name="Merged">{formatShortTime(read.mergedAt)}</Fact>}
    {isMerged && !read.mergedAt && recorded && <Fact name="Merge recorded">{formatShortTime(recorded)}</Fact>}
    {standing?.isOpen && read.draft !== null && <Fact name="Draft">{read.draft ? 'Yes, not ready for review' : 'No, ready for review'}</Fact>}
    {size && <Fact name="Size"><span className="pr-added">+{size.additions.toLocaleString()}</span> <span className="pr-removed">−{size.deletions.toLocaleString()}</span> in {plural(size.changedFiles, 'file')}</Fact>}
    {size && <Fact name="Commits">{size.commits}{item.pushes && `, ${item.pushes.length} ${item.pushes.length === 1 ? 'push' : 'pushes'} by the factory`}</Fact>}
    {size?.openedAt && <Fact name="Opened">{formatShortTime(size.openedAt)}</Fact>}
  </dl>;
}

/** The checks in words, and the same numbers as a bar. */
function Checks({ checks }: { checks: NonNullable<PullRequestState['checks']> }) {
  const parts = checkParts(checks);
  return <div className="pr-checks">
    <span>{checksWords(checks)}</span>
    {parts && <span className="pr-bar" aria-hidden="true">{parts.map(({ kind, count }) => <span key={kind} className={`pr-part ${kind}`} style={{ flexGrow: count }} />)}</span>}
  </div>;
}

/** The pull request of this attempt as the server read it last. It is there also while a later build of it runs. */
export default function PullRequestCard({ item, pullRequest }: { item: StepItem; pullRequest: { number: number; url: string } }) {
  const read = item.pullRequestState;
  const standing = standingOf(item);
  const isOpen = standing?.isOpen === true;
  const url = safeHttpUrl(pullRequest.url);
  const Icon = standing && ICONS[standing.label];
  return <section className="pr-card" aria-label={`Pull request #${pullRequest.number}`}>
    <div className="pr-head">
      {standing && Icon && <SoftPill tone={standing.tone} icon={<Icon size={13} aria-hidden="true" />}>{standing.label}</SoftPill>}
      <h4>{read?.title ? <>{read.title} <span className="pr-number">#{pullRequest.number}</span></> : `Pull request #${pullRequest.number}`}</h4>
      {url && <a className="work-btn" href={url} target="_blank" rel="noreferrer">Open pull request <ExternalLink size={15} aria-hidden="true" /></a>}
    </div>
    {read && <>
      <Branches read={read} isOpen={isOpen} />
      <Facts item={item} read={read} standing={standing} />
      {isOpen && read.checks && <Checks checks={read.checks} />}
      {(isOpen || read.state === 'open') && <PullRequestReadTime readAt={read.readAt} />}
    </>}
    {standing?.label === 'Closed' && <p className="factory-note">Spire does not read a closed pull request again. If a person opened it again, this page does not show it.</p>}
  </section>;
}
