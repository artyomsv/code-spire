import type { ReactNode } from 'react';

interface Props {
  value: number;
  label: string;
  note?: ReactNode;
}

/** A number that a reader looks for first, with what it counts beside it. */
export default function BigNumber({ value, label, note }: Props) {
  return <p className="big-number"><b>{value}</b> <span>{label}{note && <small>{note}</small>}</span></p>;
}
