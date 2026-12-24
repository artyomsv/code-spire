import { Fragment } from 'react';

interface MessagePart {
  text: string;
  /** Set only for an address that is safe to open. */
  href?: string;
}

/**
 * An https address inside a text, up to a mark a person can see: a space, a quote or an angle bracket. U+FEFF counts as a
 * space in JavaScript and cannot be seen, so it stays inside and UNSEEN refuses the address.
 */
const ADDRESS = /https:\/\/(?:[^\s<>"'`]|\ufeff)+/gi;

/** Characters nobody sees. An address with one is not the address a person reads, and a link cut before it is another one. */
const UNSEEN = /[\p{Cc}\p{Cf}\p{Default_Ignorable_Code_Point}]/u;

/** What the worker writes over a secret, an email address or a part of an address. */
const REDACTED = '[redacted';

/** Marks that end a sentence and not an address. */
const TRAILING = /[.,;:!?\]}*]$/;

/** Whether the address ends with a parenthesis that opened before it, in the sentence around it. */
function closesTheSentence(address: string): boolean {
  return address.endsWith(')') && address.split(')').length > address.split('(').length;
}

function withoutTrailingMarks(found: string): string {
  let address = found;
  while (TRAILING.test(address) || closesTheSentence(address)) address = address.slice(0, -1);
  return address;
}

/**
 * The address to open, or undefined for one that stays text: it does not parse, it holds a user name or a password, its
 * host is not the one a person reads, a part of it was redacted, or the message was cut inside it.
 */
function safeAddress(address: string): string | undefined {
  if (address.endsWith('…') || address.includes(REDACTED)) return undefined;
  let url: URL;
  try {
    url = new URL(address);
  } catch {
    return undefined;
  }
  const isReadAsWritten = address.toLowerCase().startsWith(`https://${url.host}`);
  return url.protocol === 'https:' && !url.username && !url.password && isReadAsWritten ? url.href : undefined;
}

/** The text cut into plain parts and addresses. Nothing is dropped: the parts joined are the text again. */
export function messageParts(text: string): MessagePart[] {
  const parts: MessagePart[] = [];
  let end = 0;
  for (const match of text.matchAll(ADDRESS)) {
    const address = withoutTrailingMarks(match[0]);
    const href = UNSEEN.test(match[0]) ? undefined : safeAddress(address);
    if (!href) continue;
    if (match.index > end) parts.push({ text: text.slice(end, match.index) });
    parts.push({ text: address, href });
    end = match.index + address.length;
  }
  if (end < text.length) parts.push({ text: text.slice(end) });
  return parts;
}

/**
 * A message of a vendor or a harness, word for word. The text is not trusted: it is rendered as text nodes, never as HTML
 * or Markdown, and only a plain https address in it becomes a link.
 */
export default function VendorMessage({ text }: { text: string }) {
  return <p className="run-task">{messageParts(text).map((part, index) => part.href
    ? <a key={index} href={part.href} target="_blank" rel="noopener noreferrer nofollow">{part.text}</a>
    : <Fragment key={index}>{part.text}</Fragment>)}</p>;
}
