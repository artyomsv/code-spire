import { CircleHelp } from 'lucide-react';
import CriteriaList from './CriteriaList';
import FactoryDocument from './FactoryDocument';
import Fold from './Fold';
import { documentSections, listParts, saysNothing, sectionNamed, type DocumentSection } from './documentSections';

/** What a part answers, for the titles that the factory's own prompt asks for. */
const NOTES = new Map([['context', 'Why this change is necessary'], ['out of scope', 'What the factory does not do']]);
/** A line in bold alone is the title of what comes after it. */
const BOLD_TITLE = /^\s*\*\*([^*\n]+?):?\*\*:?[ \t]*\n([\s\S]*\S[\s\S]*)$/;

const Text = ({ text }: { text: string }) => text.trim() ? <FactoryDocument text={text} /> : null;

/** An open question can stop the work later, so each one stands out. A part that says "None" does not. */
function Questions({ body }: { body: string }) {
  if (saysNothing(body)) return <p className="factory-note">No open questions.</p>;
  const list = listParts(body);
  return <>
    <Text text={list?.before ?? ''} />
    {(list?.items ?? [body]).map((question, index) => <div key={index} className="question-box">
      <CircleHelp size={15} aria-hidden="true" /><strong>Open question</strong><FactoryDocument text={question} />
    </div>)}
    <Text text={list?.after ?? ''} />
  </>;
}

function Criteria({ section }: { section: DocumentSection }) {
  const list = listParts(section.body);
  if (!list) return <Fold title={section.title} isOpen><FactoryDocument text={section.body} /></Fold>;
  return <Fold title={section.title} end={`${list.items.length} ${list.items.length === 1 ? 'criterion' : 'criteria'}`} isOpen>
    <Text text={list.before} />
    <CriteriaList items={list.items} />
  </Fold>;
}

/** What the writer put after the criteria: under its own title when it has one. */
function AfterCriteria({ text }: { text: string }) {
  const titled = BOLD_TITLE.exec(text);
  return titled ? <Fold title={titled[1]}><FactoryDocument text={titled[2]} /></Fold> : <Text text={text} />;
}

/** What the work is for first, then what is still open; the rest opens on a click. A text with no Outcome is drawn whole. */
export default function SpecificationSections({ text }: { text: string }) {
  const { intro, sections } = documentSections(text);
  const outcome = sectionNamed(sections, 'outcome');
  if (!outcome) return <FactoryDocument text={text} />;
  const criteria = sectionNamed(sections, 'acceptance criteria');
  const questions = sections.filter(section => section.title.toLowerCase() === 'open questions');
  const rest = sections.filter(section => section !== outcome && section !== criteria && !questions.includes(section));
  return <div className="doc-sections">
    <Text text={intro} />
    <section className="doc-lead" aria-label="Outcome"><FactoryDocument text={outcome.body} /></section>
    {questions.map((section, index) => <Questions key={index} body={section.body} />)}
    {criteria && <Criteria section={criteria} />}
    {rest.map((section, index) => <Fold key={index} title={section.title} end={NOTES.get(section.title.toLowerCase())}><FactoryDocument text={section.body} /></Fold>)}
    {criteria && <AfterCriteria text={listParts(criteria.body)?.after ?? ''} />}
  </div>;
}
