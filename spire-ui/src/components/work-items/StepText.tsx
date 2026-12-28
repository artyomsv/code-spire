import FactoryDocument, { SourceToggle } from './FactoryDocument';
import { sentences } from './sentences';

/** A list, a heading, a table, a quote, a fenced block or a second paragraph: the writer gave the text a form of its own. */
const HAS_FORM = /^\s*(?:[-*+>|]\s|\d+[.)]\s|#{1,6}\s|`{3}|~{3}|\|)|\n[ \t]*\r?\n/m;
/** Emphasis, a link or a list inside the line can hold the end of a sentence, and a cut there would break it. */
const HAS_MARKS = /\*|__|~~|\]\(|(?:^|\s)_|(?:^|\s)\d+[.)]\s/;
const CODE_SPAN = /(`+)(?!`)[\s\S]*?[^`]\1(?!`)/g;

const isOneParagraph = (text: string) => !HAS_FORM.test(text.trim()) && !HAS_MARKS.test(text.replace(CODE_SPAN, ''));

interface Props {
  text: string;
  label: string;
  /** The text is being approved, so its source comes first, and the drawing writes out every address. */
  isDecision?: boolean;
}

/** A text of a plan step. One long paragraph is drawn as one point for each sentence; a text with its own form keeps it. */
export default function StepText({ text, label, isDecision = false }: Props) {
  const parts = isOneParagraph(text) ? sentences(text) : [];
  return <SourceToggle text={text} label={label} isDecision={isDecision}>
    {parts.length > 1
      ? <ul className="doc-points">{parts.map((part, index) => <li key={index}><FactoryDocument text={part} isDecision={isDecision} /></li>)}</ul>
      : <FactoryDocument text={text} isDecision={isDecision} />}
  </SourceToggle>;
}
