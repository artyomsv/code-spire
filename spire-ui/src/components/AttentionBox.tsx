import type { ReactNode } from 'react';
import { UserRound, type LucideIcon } from 'lucide-react';

export type AttentionTone = 'attention' | 'progress' | 'failed' | 'done' | 'neutral';

export interface Appearance {
  tone: AttentionTone;
  icon: LucideIcon;
}

const ATTENTION: Appearance = { tone: 'attention', icon: UserRound };

interface Props {
  title: ReactNode;
  /** A few muted words beside the title. */
  note?: ReactNode;
  /** What it is about, in a sentence or two under the title. */
  summary?: ReactNode;
  /** On the right of the title: figures, or the one button for the whole box. */
  aside?: ReactNode;
  /** Lists, details and buttons, under the title in the full width of the box. */
  children?: ReactNode;
  /** Only a box that stays on screen while its state changes needs another one. */
  appearance?: Appearance;
  /** Names the box as a region. */
  label?: string;
  /** Keeps the box off the edges of a card that has no padding of its own. */
  isInset?: boolean;
}

/** Whether a part has something to show. A zero is a figure, not an empty part. */
function hasContent(part: ReactNode): boolean {
  return part === 0 || Boolean(part);
}

/** Something a person must do or decide. Every screen uses this one box, so it looks the same everywhere. */
export default function AttentionBox({ title, note, summary, aside, children, appearance = ATTENTION, label, isInset = false }: Props) {
  const { tone, icon: Icon } = appearance;
  return <section className={`attention-box attention-box-${tone} ${isInset ? 'attention-box-inset' : ''}`} aria-label={label}>
    <div className="attention-box-head">
      <Icon size={15} aria-hidden="true" />
      <div className="attention-box-words">
        <p className="attention-box-title"><strong>{title}</strong>{hasContent(note) && <> <span>{note}</span></>}</p>
        {hasContent(summary) && <div className="attention-box-summary">{summary}</div>}
      </div>
      {hasContent(aside) && <div className="attention-box-aside">{aside}</div>}
    </div>
    {children}
  </section>;
}
