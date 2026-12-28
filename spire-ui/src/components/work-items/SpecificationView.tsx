import FactoryDocument, { SourceToggle } from './FactoryDocument';
import { documentSections, type DocumentSection } from './documentSections';
import type { DraftComment, WrittenArtifact } from './workDraftApi';

interface Props {
  specification: WrittenArtifact;
  /** The ticket, linked while the comment has no address of its own. */
  ticketLink: string;
  /** The text is being approved: nothing is folded and the order is the writer's, so nobody approves a text they did not see. */
  isDecision?: boolean;
}

/** Only an address the tracker returned is opened; a bare comment id is not a link. */
const isAddress = (ref: string | null) => !!ref && /^https?:\/\//.test(ref);

/** Where the specification stands on the ticket, in words, with the link that shows it. */
function CommentLine({ comment, ticketLink }: { comment: DraftComment | null; ticketLink: string }) {
  if (!comment) return <p className="prov-note">This tracker takes no comments, so the specification is only shown here.</p>;
  if (comment.state === 'refused') return <p className="prov-note">The specification was not posted to the ticket.</p>;
  const sent = comment.state === 'sent';
  const href = sent && comment.ref && isAddress(comment.ref) ? comment.ref : ticketLink;
  return <p className="factory-note"><a href={href} target="_blank" rel="noreferrer">{sent ? 'Posted to the ticket' : 'Being posted to the ticket'}</a></p>;
}

const isNamed = (section: DocumentSection, name: string) => section.title.toLowerCase() === name;
const countItems = (body: string) => body.match(/^(?:[-*+]|\d+[.)])[ \t]/gm)?.length ?? 0;

function OpenSection({ section }: { section: DocumentSection }) {
  return <section><h4>{section.title}</h4><FactoryDocument text={section.body} /></section>;
}

function FoldedSection({ section }: { section: DocumentSection }) {
  const items = countItems(section.body);
  return <details className="work-more doc-more">
    <summary>{section.title}{items > 0 && <span className="prov-sub"> · {items}</span>}</summary>
    <FactoryDocument text={section.body} />
  </details>;
}

/** What the work is for first, then what is still open; the rest opens on a click. A text with no Outcome is drawn whole. */
function Specification({ text }: { text: string }) {
  const { intro, sections } = documentSections(text);
  const outcome = sections.find(section => isNamed(section, 'outcome'));
  if (!outcome) return <FactoryDocument text={text} />;
  const questions = sections.filter(section => isNamed(section, 'open questions'));
  const rest = sections.filter(section => section !== outcome && !questions.includes(section));
  return <div className="doc-sections">
    {intro.trim() && <FactoryDocument text={intro} />}
    {[outcome, ...questions].map((section, index) => <OpenSection key={index} section={section} />)}
    {rest.map((section, index) => <FoldedSection key={index} section={section} />)}
  </div>;
}

/**
 * The specification the factory wrote (M4 slice 3, §6.10). It is model output from a ticket anyone could write, so
 * {@link FactoryDocument} draws it: no HTML, no image from an address, and its source as stored on request.
 */
export default function SpecificationView({ specification, ticketLink, isDecision = false }: Props) {
  const { text } = specification;
  return <div>
    <p className="prov-sub">Specification — written by the factory · digest <code>{specification.sha256.slice(0, 12)}</code></p>
    <SourceToggle text={text} label="Specification text">{isDecision ? <FactoryDocument text={text} isDecision /> : <Specification text={text} />}</SourceToggle>
    <CommentLine comment={specification.comment} ticketLink={ticketLink} />
  </div>;
}
