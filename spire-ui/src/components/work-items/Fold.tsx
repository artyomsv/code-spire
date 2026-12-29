import { useState, type ReactNode } from 'react';
import { ChevronRight } from 'lucide-react';

interface Props {
  title: string;
  /** Said beside the title, a count for example. */
  note?: ReactNode;
  /** Said at the right end. */
  end?: ReactNode;
  /** How it starts. Later only a person opens or closes it, so a live update never takes a text away from a reader. */
  isOpen?: boolean;
  /** Its rows go from edge to edge. */
  isFlush?: boolean;
  children: ReactNode;
}

/** One panel of a step that opens on a click. */
export default function Fold({ title, note, end, isOpen = false, isFlush = false, children }: Props) {
  const [startsOpen] = useState(isOpen);
  return <details className="fold" open={startsOpen}>
    <summary>
      <ChevronRight className="fold-mark" size={15} aria-hidden="true" />
      <span className="fold-title">{title}</span>
      {note && <span className="fold-note">{note}</span>}
      {end && <span className="fold-end">{end}</span>}
    </summary>
    <div className={isFlush ? 'fold-body flush' : 'fold-body'}>{children}</div>
  </details>;
}
