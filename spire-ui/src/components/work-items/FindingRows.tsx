import { useState } from 'react';
import { ChevronRight, ExternalLink } from 'lucide-react';
import { safeHttpUrl } from '../../render';
import Fold from './Fold';
import ShortText from './ShortText';
import SoftPill, { type PillTone } from './SoftPill';
import { useOpenRows } from './useOpenRows';
import type { ReviewFindingLine, ReviewFindingState } from './workReviewApi';

const SHOWN = 8;

const STATE_WORDS: Record<ReviewFindingState, string> = { new: 'new', still_open: 'still open', fixed: 'fixed', declined: 'declined',
  acknowledged: 'acknowledged', superseded: 'superseded', not_posted: 'not posted' };

const SEVERITIES = new Map<string, { label: string; tone: PillTone }>([['critical', { label: 'Critical', tone: 'crit' }],
  ['warning', { label: 'Warning', tone: 'warn' }], ['suggestion', { label: 'Suggestion', tone: 'blue' }], ['nit', { label: 'Nit', tone: 'muted' }]]);

/** One finding in one line. The style cuts the text while the row is closed, so a screen reader always gets all of it. */
function Finding({ finding, onOpen }: { finding: ReviewFindingLine; onOpen: (isOpen: boolean) => void }) {
  const url = safeHttpUrl(finding.url ?? undefined);
  const severity = SEVERITIES.get(finding.sev);
  return <details className="finding-row" onToggle={event => { event.stopPropagation(); onOpen(event.currentTarget.open); }}>
    <summary>
      <SoftPill tone={severity?.tone ?? 'muted'}>{severity?.label ?? finding.sev}</SoftPill>
      <span className="finding-text"><ShortText text={finding.message || 'No text recorded'} /></span>
      <span className="finding-loc" title={finding.loc}>{finding.loc.split('/').pop()}</span>
      <ChevronRight className="fold-mark" size={15} aria-hidden="true" />
    </summary>
    <div className="finding-more">
      <code>{finding.loc}</code>
      <span>{STATE_WORDS[finding.state] ?? finding.state}{finding.round !== null && ` in round ${finding.round}`}</span>
      {url && <a href={url} target="_blank" rel="noreferrer">Open comment <ExternalLink size={13} aria-hidden="true" /></a>}
    </div>
  </details>;
}

/** The same finding keeps its key while its state or its place changes, so a row that a person reads stays open. */
function keysOf(findings: ReviewFindingLine[]): string[] {
  const seen = new Map<string, number>();
  return findings.map(({ url, loc, message }) => {
    const name = url ?? `${loc}:${message}`;
    const count = seen.get(name) ?? 0;
    seen.set(name, count + 1);
    return `${name}:${count}`;
  });
}

interface Props {
  label: string;
  findings: ReviewFindingLine[];
  tone: PillTone;
  isOpen?: boolean;
  /** What is true of every finding in the group. */
  note?: string;
}

/** A group of findings with its count: the first 8, then all of them on demand. An empty group is not shown. */
export default function FindingRows({ label, findings, tone, isOpen = false, note }: Props) {
  const [isWhole, setWhole] = useState(false);
  const { setRow, reach } = useOpenRows(SHOWN);
  if (findings.length === 0) return null;
  const keys = keysOf(findings);
  const shown = isWhole ? findings : findings.slice(0, reach(keys));
  const hidden = findings.length - shown.length;
  return <Fold title={label} note={<SoftPill tone={tone}>{findings.length}</SoftPill>} isOpen={isOpen} isFlush>
    {note && <p className="finding-note">{note}</p>}
    <div role="list" aria-label={label}>
      {shown.map((finding, index) => <div role="listitem" key={keys[index]}><Finding finding={finding} onOpen={isRowOpen => setRow(keys[index], isRowOpen)} /></div>)}
    </div>
    {hidden > 0 && <button type="button" className="text-btn finding-rest" onClick={() => setWhole(true)}>Show {hidden} more</button>}
  </Fold>;
}
