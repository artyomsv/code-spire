import { useState, type ReactNode } from 'react';
import ReactMarkdown, { type Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { safeHttpUrl } from '../../render';
import { everyWord } from './everyWord';
import { isDrawable } from './isDrawable';

function ExternalLink({ href, children }: { href: string; children: ReactNode }) {
  return <a href={href} target="_blank" rel="noopener noreferrer nofollow">{children}</a>;
}

interface DrawnNode { type: string; tagName?: string; children?: DrawnNode[] }

const holdsImage = (node: DrawnNode | undefined): boolean =>
  node?.children?.some(child => child.tagName === 'img' || holdsImage(child)) ?? false;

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

/**
 * Called as a function and not as an element, so that a text it cannot draw is caught here: one nested too deep would
 * otherwise take down the page, and the decision with it. {@link ReactMarkdown} uses no hook.
 */
function drawn(text: string, isDecision: boolean) {
  const source = <><p>This text is too complex to draw. This is its source:</p><pre className="doc-source">{text}</pre></>;
  if (!isDrawable(text)) return source;
  try {
    return ReactMarkdown({ children: text, remarkPlugins: [remarkGfm, [everyWord, { isDecision }]], components: COMPONENTS });
  } catch {
    return source;
  }
}

interface DocumentProps {
  text: string;
  /** The text is being approved: every address is written out, so a link cannot name another place than it opens. */
  isDecision?: boolean;
}

/**
 * A text the factory wrote, drawn as a document. It is model output from a ticket anyone could write, so it is Markdown
 * and nothing else: raw HTML stays text (no `rehype-raw`), links open http and https only, and no image is ever loaded.
 * Whole parts that Markdown would leave out are drawn too ({@link everyWord}), but not each mark: a decision opens on the
 * stored text ({@link SourceToggle}).
 */
export default function FactoryDocument({ text, isDecision = false }: DocumentProps) {
  return <div className="md doc">{drawn(text, isDecision)}</div>;
}

interface SourceProps {
  text: string;
  /** Names the text for assistive technology, in both forms. */
  label: string;
  /** The text is being approved, so the stored text comes first: Markdown takes characters such as * _ \ for marks. */
  isDecision?: boolean;
  /** Said in the line of the button, for a reader: before it and after it. */
  foot?: { start: ReactNode; end: ReactNode };
  children: ReactNode;
}

/** The text as drawn by `children`, or exactly as it is stored: an approval binds the digest of the stored text. */
export function SourceToggle({ text, label, isDecision = false, foot, children }: SourceProps) {
  const [isSource, setIsSource] = useState(isDecision);
  const toggle = <button type="button" className={isDecision ? 'btn-ghost sm' : 'text-btn'} onClick={() => setIsSource(!isSource)}>{isSource ? 'Show formatted' : 'Show source'}</button>;
  return <div className="doc-frame">
    {isDecision && toggle}
    {isDecision && !isSource && <p className="prov-note">The formatted text can leave out marks such as * _ and \. Choose Show source to see the stored text.</p>}
    {isSource ? <pre className="doc-source" aria-label={label}>{text}</pre> : <div role="group" aria-label={label}>{children}</div>}
    {!isDecision && <div className="doc-foot">{foot?.start}{toggle}{foot?.end}</div>}
  </div>;
}
