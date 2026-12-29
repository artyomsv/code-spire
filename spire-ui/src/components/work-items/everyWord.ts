/** The parts of a Markdown tree node that {@link everyWord} reads. */
interface TextNode {
  type: string;
  children?: TextNode[];
  value?: string;
  url?: string;
  alt?: string | null;
  title?: string | null;
  label?: string | null;
  identifier?: string;
  lang?: string | null;
  meta?: string | null;
  align?: (string | null)[] | null;
}
type Rewrite = (node: TextNode) => TextNode[];

/** More levels than any text for a reader has. Drawing goes down level by level, and thousands end the browser's stack. */
const MAX_DEPTH = 60;
const MAX_CELLS = 5000;

const words = (value: string): TextNode => ({ type: 'text', value });
const paragraph = (value: string): TextNode => ({ type: 'paragraph', children: [words(value)] });
const address = (node: TextNode) => `${node.url}${node.title ? ` "${node.title}"` : ''}`;
const columnsOf = (table: TextNode) => Math.max(0, ...(table.children ?? []).map(row => row.children?.length ?? 0));
const textOf = (node: TextNode): string => node.value ?? (node.children ?? []).map(textOf).join('');

/** A table is drawn with every row as wide as its widest one, so a short text can ask for millions of cells. */
function cellsOf(node: TextNode): number {
  return node.type === 'table' ? columnsOf(node) * (node.children?.length ?? 0) : 0;
}

/** Every link definition by its name; the first one in the text counts, as in Markdown. Refuses a tree too large to draw. */
function definitionsOf(tree: TextNode): Map<string, TextNode> {
  const definitions = new Map<string, TextNode>();
  const waiting = [{ node: tree, depth: 0 }];
  let cells = 0;
  for (let next = waiting.pop(); next; next = waiting.pop()) {
    const { node, depth } = next;
    cells += cellsOf(node);
    if (depth > MAX_DEPTH || cells > MAX_CELLS) throw new Error('The text is too complex to draw.');
    if (node.type === 'definition' && node.identifier && !definitions.has(node.identifier)) definitions.set(node.identifier, node);
    // The last one in is the first one out, so the children go in backwards to come out in the order of the text.
    for (const child of [...(node.children ?? [])].reverse()) waiting.push({ node: child, depth: depth + 1 });
  }
  return definitions;
}

/** A link or an image that names a definition becomes one with the address of its own. */
function resolved(node: TextNode, type: string, definitions: Map<string, TextNode>): TextNode {
  const target = definitions.get(node.identifier ?? '');
  return target ? { type, url: target.url, title: target.title, alt: node.alt, children: node.children } : node;
}

/** What Markdown reads and never draws: link definitions, footnotes and the cells past the header of a table. */
function drawLost(definitions: Map<string, TextNode>): Rewrite {
  return node => {
    switch (node.type) {
      case 'definition':
        return [paragraph(`[${node.label}]: ${address(node)}`)];
      case 'linkReference':
        return [resolved(node, 'link', definitions)];
      case 'imageReference':
        return [resolved(node, 'image', definitions)];
      case 'footnoteDefinition':
        return [paragraph(`[^${node.label}]:`), ...(node.children ?? [])];
      case 'footnoteReference':
        return [words(`[^${node.label}]`)];
      case 'table':
        return [{ ...node, align: Array.from({ length: columnsOf(node) }, (_, index) => node.align?.[index] ?? null) }];
      default:
        return [node];
    }
  };
}

/** What the page shows only on a click or not at all: where a link goes, and the words after the fence of a code block. */
const writeAddress: Rewrite = node => {
  if (node.type === 'code' && node.lang) return [paragraph([node.lang, node.meta].filter(Boolean).join(' ')), node];
  const isPlain = node.type === 'link' && !node.title && textOf(node) === node.url;
  if ((node.type === 'link' || node.type === 'image') && !isPlain) return [node, words(` (${address(node)})`)];
  return [node];
};

function rewritten(node: TextNode, rewrite: Rewrite): TextNode {
  return node.children ? { ...node, children: node.children.map(child => rewritten(child, rewrite)).flatMap(rewrite) } : node;
}

/**
 * A remark plugin that leaves no word of a text undrawn. The text comes from a ticket anyone could write and goes to an
 * agent, so what Markdown hides from the reader must be on the page. In a decision, so must every address.
 * It keeps words, not marks: a path can still lose stars or underscores, so SourceToggle opens a decision on the stored text
 * and warns in the formatted view.
 */
export function everyWord({ isDecision }: { isDecision: boolean }) {
  return (tree: TextNode) => {
    const lost = drawLost(definitionsOf(tree));
    return rewritten(tree, isDecision ? node => lost(node).flatMap(writeAddress) : lost);
  };
}
