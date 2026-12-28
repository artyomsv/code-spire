import type { ReactNode } from 'react';
import { safeHttpUrl } from '../../render';

/** Code in marks, a reference, a path to a file, and a name such as `commit_refs_rules` that the writer did not mark. */
const PIECES = /(`[^`\n]+`|(?<![\w./-])[\w.-]+\/[\w.-]+#\d+\b|(?<![\w./:-])(?:[\w.-]+\/){2,}[\w-]+\.\w+(?::\d+)?\b(?!\/)|(?<![\w./:-])[a-z]+(?:_[a-z0-9]+)+\b(?![/.(]))/;
const PATH = /^(?:[\w.-]+\/){2,}([\w-]+\.\w+(?::\d+)?)$/;
const NAME = /^[a-z]+(?:_[a-z0-9]+)+$/;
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
  const path = PATH.exec(piece);
  if (path) return <code title={piece}>{path[1]}</code>;
  if (NAME.test(piece)) return <code>{piece}</code>;
  const reference = REFERENCE.exec(piece);
  if (!reference || reference[1].toLowerCase() !== own?.repository) return piece;
  return <a href={own.base + reference[2]} title={piece} target="_blank" rel="noreferrer">#{reference[2]}</a>;
}

/**
 * One line that the factory wrote: code in a code font, a path by its file name with the whole path as the tooltip, and a reference to the item's own repository as a short link. The
 * text decides no address: a reference to any other repository stays as it is written, or the short form would lie.
 */
export default function ShortText({ text, trackerUrl }: Props) {
  const own = ownIssues(trackerUrl);
  return <>{text.split(PIECES).map((piece, index) => <span key={index}>{pieceOf(piece, own)}</span>)}</>;
}
