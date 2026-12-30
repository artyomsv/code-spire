import type { ReactNode } from 'react';
import { ExternalLink } from 'lucide-react';
import FactoryDocument, { SourceToggle } from './FactoryDocument';
import SpecificationSections from './SpecificationSections';
import type { DraftComment, WrittenArtifact } from './workDraftApi';

interface Props {
  specification: WrittenArtifact;
  /** The ticket, linked while the comment has no address of its own. */
  ticketLink: string;
  /** The text is being approved: nothing is folded and the order is the writer's, so nobody approves a text they did not see. */
  isDecision?: boolean;
  /** Who wrote it and at what cost, for a reader. */
  origin?: ReactNode;
  /** What writing it cost, for a person who decides about it. */
  cost?: ReactNode;
}

/** Only an address the tracker returned is opened; a bare comment id is not a link. */
const isAddress = (ref: string | null) => !!ref && /^https?:\/\//.test(ref);

/** Where the specification stands on the ticket, in words, with the link that shows it. */
function CommentLine({ comment, ticketLink }: { comment: DraftComment | null; ticketLink: string }) {
  if (!comment) return <p className="prov-note">This tracker takes no comments, so the specification is only shown here.</p>;
  if (comment.state === 'refused') return <p className="prov-note">The specification was not posted to the ticket.</p>;
  const sent = comment.state === 'sent';
  const href = sent && comment.ref && isAddress(comment.ref) ? comment.ref : ticketLink;
  return <p className="factory-note"><a href={href} target="_blank" rel="noreferrer">{sent ? 'Posted to the ticket' : 'Being posted to the ticket'} <ExternalLink size={13} aria-hidden="true" /></a></p>;
}

/**
 * The specification the factory wrote (M4 slice 3, §6.10). It is model output from a ticket anyone could write, so
 * {@link FactoryDocument} draws it: no HTML, no image from an address, and its source as stored on request.
 */
export default function SpecificationView({ specification, ticketLink, isDecision = false, origin = 'Written by the factory', cost }: Props) {
  const { text, comment } = specification;
  const digest = <code>{specification.sha256.slice(0, 12)}</code>;
  const posted = <CommentLine comment={comment} ticketLink={ticketLink} />;
  if (!isDecision) {
    return <SourceToggle text={text} label="Specification text" foot={{ start: <p className="doc-origin">{origin}</p>, end: <>{posted}<p>digest {digest}</p></> }}>
      <SpecificationSections text={text} />
    </SourceToggle>;
  }
  return <div>
    <p className="prov-sub">Specification — written by the factory · digest {digest} {cost}</p>
    <SourceToggle text={text} label="Specification text" isDecision><FactoryDocument text={text} isDecision /></SourceToggle>
    {posted}
  </div>;
}
