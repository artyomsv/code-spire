import { useState, type ReactNode } from 'react';
import ReactMarkdown, { type Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { safeHttpUrl } from '../../render';
import { everyWord } from './everyWord';

function ExternalLink({ href, children }: { href: string; children: ReactNode }) {
  return <a href={href} target="_blank" rel="noopener noreferrer nofollow">{children}</a>;
}

const holdsImage = (node: { children?: { type: string; tagName?: string }[] } | undefined) =>
  node?.children?.some(child => child.tagName === 'img') ?? false;

const COMPONENTS: Components = {
  a({ node, href, children }) {
    const safe = safeHttpUrl(href);
    if (!safe) return <>{children}</>;
    // An image is a link of its own here, and a link cannot hold another one.
    if (holdsImage(node)) return <>{children} (<ExternalLink href={safe}>link</ExternalLink>)</>;
    return <ExternalLink href={safe}>{children}</ExternalLink>;
  },
  // Never loaded: an address in the text could tell a stranger that somebody opened it.
  img({ src, alt }) {
    const safe = typeof src === 'string' ? safeHttpUrl(src) : undefined;
    const name = `Image: ${alt || 'no description'}`;
    return safe ? <ExternalLink href={safe}>{name}</ExternalLink> : <>{name}</>;
  },
  pre({ node, children }) {
    const code = node?.children[0];
    const classes = code?.type === 'element' ? code.properties.className : null;
    if (!Array.isArray(classes) || !classes.includes('language-mermaid')) return <pre>{children}</pre>;
    return <figure aria-label="Diagram source"><figcaption>Diagram source</figcaption><pre>{children}</pre></figure>;
  },
  table({ children }) {
    return <div className="doc-table"><table>{children}</table></div>;
  },
};

interface DocumentProps {
  text: string;
  /** The text is being approved: every address is written out, so a link cannot name another place than it opens. */
  isDecision?: boolean;
}

/**
 * A text the factory wrote, drawn as a document. It is model output from a ticket anyone could write, so it is Markdown
 * and nothing else: raw HTML stays text (no `rehype-raw`), links open http and https only, and no image is ever loaded.
 * What Markdown would leave out is drawn too ({@link everyWord}).
 */
export default function FactoryDocument({ text, isDecision = false }: DocumentProps) {
  return <div className="md doc"><ReactMarkdown remarkPlugins={[remarkGfm, [everyWord, { isDecision }]]} components={COMPONENTS}>{text}</ReactMarkdown></div>;
}

interface SourceProps {
  text: string;
  /** Names the text for assistive technology, in both forms. */
  label: string;
  children: ReactNode;
}

/** The text as drawn by `children`, or exactly as it is stored: an approval binds the digest of the stored text. */
export function SourceToggle({ text, label, children }: SourceProps) {
  const [isSource, setIsSource] = useState(false);
  return <div className="doc-frame">
    <button type="button" className="btn-ghost sm" onClick={() => setIsSource(!isSource)}>{isSource ? 'Show formatted' : 'Show source'}</button>
    {isSource ? <pre className="doc-source" aria-label={label}>{text}</pre> : <div role="group" aria-label={label}>{children}</div>}
  </div>;
}
