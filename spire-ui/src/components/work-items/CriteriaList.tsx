import FactoryDocument from './FactoryDocument';
import { pointsOf } from './sentences';

/** The first sentence says what must be true. The others open on a click, and nothing of the text is left out. */
function Criterion({ text }: { text: string }) {
  const [first, ...rest] = pointsOf(text);
  if (rest.length === 0) return <FactoryDocument text={text} />;
  return <details className="criterion">
    <summary><FactoryDocument text={first} /> <span className="criterion-more">+{rest.length} more</span></summary>
    <FactoryDocument text={rest.join(' ')} />
  </details>;
}

/** The acceptance criteria as a numbered list that a person scans. */
export default function CriteriaList({ items }: { items: string[] }) {
  return <ol className="criteria">{items.map((item, index) => <li key={index}><Criterion text={item} /></li>)}</ol>;
}
