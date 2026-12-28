import type { ReactNode } from 'react';
import { safeHttpUrl } from '../../render';

const PIECES = /(`[^`\n]+`|(?<![\w./-])[\w.-]+\/[\w.-]+#\d+\b)/;
const REFERENCE = /^([\w.-]+\/[\w.-]+)#(\d+)$/;

interface Props {
  text: string;
  /** The item's own ticket, whose repository is the only one a reference may link to. */
  trackerUrl?: string;
}

/** `https://host/owner/repo/issues/` of a ticket and its `owner/repo`; null for a tracker with other addresses. */
function ownIssues(trackerUrl: string | undefined) {
  const parts = /^(https?:\/\/[^/]+\/([\w.-]+\/[\w.-]+)\/issues\/)\d+$/.exec(safeHttpUrl(trackerUrl) ?? '');
  return parts && { base: parts[1], repository: parts[2].toLowerCase() };
}

function pieceOf(piece: string, own: ReturnType<typeof ownIssues>): ReactNode {
  if (piece.startsWith('`') && piece.length > 2) return <code>{piece.slice(1, -1)}</code>;
  const reference = REFERENCE.exec(piece);
  if (!reference || reference[1].toLowerCase() !== own?.repository) return piece;
  return <a href={own.base + reference[2]} title={piece} target="_blank" rel="noreferrer">#{reference[2]}</a>;
}

/**
 * One line that the factory wrote: code in a code font, and a reference to the item's own repository as a short link. The
 * text decides no address: a reference to any other repository stays as it is written, or the short form would lie.
 */
export default function ShortText({ text, trackerUrl }: Props) {
  const own = ownIssues(trackerUrl);
  return <>{text.split(PIECES).map((piece, index) => <span key={index}>{pieceOf(piece, own)}</span>)}</>;
}
