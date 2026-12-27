import FactoryDocument, { SourceToggle } from './FactoryDocument';
import { sentences } from './sentences';

/** A list, a heading, a table, a quote, a fenced block or a second paragraph: the writer gave the text a form of its own. */
const HAS_FORM = /^\s*(?:[-*+>|]\s|\d+[.)]\s|#{1,6}\s|`{3}|~{3}|\|)|\n[ \t]*\r?\n/m;

/** A text of a plan step. One long paragraph is drawn as one point for each sentence; a text with its own form keeps it. */
export default function StepText({ text, label }: { text: string; label: string }) {
  const parts = HAS_FORM.test(text.trim()) ? [] : sentences(text);
  return <SourceToggle text={text} label={label}>
    {parts.length > 1
      ? <ul className="doc-points">{parts.map((part, index) => <li key={index}><FactoryDocument text={part} /></li>)}</ul>
      : <FactoryDocument text={text} />}
  </SourceToggle>;
}
