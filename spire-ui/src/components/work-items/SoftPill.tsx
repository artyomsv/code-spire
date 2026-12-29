import type { ReactNode } from 'react';

export type PillTone = 'good' | 'warn' | 'crit' | 'iris' | 'muted' | 'blue';

interface Props {
  tone: PillTone;
  icon?: ReactNode;
  children: ReactNode;
}

/** A state in a few words. The words say it, and the colour only repeats it. */
export default function SoftPill({ tone, icon, children }: Props) {
  return <span className={`soft-pill ${tone}`}>{icon}{children}</span>;
}
