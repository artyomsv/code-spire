import FactoryDocument, { SourceToggle } from './FactoryDocument';
import { pointsOf } from './sentences';

interface Props {
  text: string;
  label: string;
  /** The text is being approved, so its source comes first, and the drawing writes out every address. */
  isDecision?: boolean;
  /** Each point is a proof: a tick before it, green once the step passed. */
  proof?: 'open' | 'passed';
}

/** A text of a plan step. One long paragraph is drawn as one point for each sentence; a text with its own form keeps it. */
export default function StepText({ text, label, isDecision = false, proof }: Props) {
  const parts = pointsOf(text);
  const isList = parts.length > 1 || (proof !== undefined && parts.length === 1);
  return <SourceToggle text={text} label={label} isDecision={isDecision}>
    {isList
      ? <ul className={['doc-points', proof && 'ticks', proof === 'passed' && 'passed'].filter(Boolean).join(' ')}>{parts.map((part, index) => <li key={index}><FactoryDocument text={part} isDecision={isDecision} /></li>)}</ul>
      : <FactoryDocument text={text} isDecision={isDecision} />}
  </SourceToggle>;
}
