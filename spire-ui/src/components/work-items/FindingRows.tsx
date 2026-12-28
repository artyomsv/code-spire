import { useState } from 'react';
import { ExternalLink } from 'lucide-react';
import { safeHttpUrl } from '../../render';
import { useOpenRows } from './useOpenRows';
import type { ReviewFindingLine, ReviewFindingState } from './workReviewApi';

const SHOWN = 8;

const STATE_WORDS: Record<ReviewFindingState, string> = { new: 'new', still_open: 'still open', fixed: 'fixed', declined: 'declined',
  acknowledged: 'acknowledged', superseded: 'superseded', not_posted: 'not posted' };

/** One finding in one line. The style cuts the text while the row is closed, so a screen reader always gets all of it. */
function Finding({ finding, onOpen }: { finding: ReviewFindingLine; onOpen: (isOpen: boolean) => void }) {
  const url = safeHttpUrl(finding.url ?? undefined);
  return <details className={`finding-row ${finding.sev}`} onToggle={event => { event.stopPropagation(); onOpen(event.currentTarget.open); }}>
    <summary>
      <span className="sev">{finding.sev}</span>
      <span className="finding-text">{finding.message || 'No text recorded'}</span>
      <span className="finding-loc">{finding.loc}</span>
    </summary>
    <p className="prov-sub">{STATE_WORDS[finding.state] ?? finding.state}{finding.round !== null && ` in round ${finding.round}`}
      {url && <> · <a href={url} target="_blank" rel="noreferrer">Open comment <ExternalLink size={12} aria-hidden="true" /></a></>}</p>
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
  isOpen?: boolean;
  /** What is true of every finding in the group. */
  note?: string;
}

/** A group of findings with its count: the first 8, then all of them on demand. An empty group is not shown. */
export default function FindingRows({ label, findings, isOpen = false, note }: Props) {
  const [isWhole, setWhole] = useState(false);
  const { setRow, reach } = useOpenRows(SHOWN);
  if (findings.length === 0) return null;
  const keys = keysOf(findings);
  const shown = isWhole ? findings : findings.slice(0, reach(keys));
  const hidden = findings.length - shown.length;
  return <details className="finding-group" open={isOpen}>
    <summary>{label} <span className="count">{findings.length}</span></summary>
    {note && <p className="prov-sub">{note}</p>}
    <div role="list" aria-label={label}>
      {shown.map((finding, index) => <div role="listitem" key={keys[index]}><Finding finding={finding} onOpen={isRowOpen => setRow(keys[index], isRowOpen)} /></div>)}
    </div>
    {hidden > 0 && <button type="button" className="btn-ghost sm" onClick={() => setWhole(true)}>Show {hidden} more</button>}
  </details>;
}
