/** The parts of a Markdown tree node that {@link everyWord} reads. */
interface TextNode {
  type: string;
  children?: TextNode[];
  value?: string;
  url?: string;
  title?: string | null;
  label?: string | null;
  lang?: string | null;
  meta?: string | null;
  align?: (string | null)[] | null;
}

const words = (value: string): TextNode => ({ type: 'text', value });
const paragraph = (value: string): TextNode => ({ type: 'paragraph', children: [words(value)] });
const address = (node: TextNode) => `${node.url}${node.title ? ` "${node.title}"` : ''}`;
const textOf = (node: TextNode): string => node.value ?? (node.children ?? []).map(textOf).join('');

/** What Markdown reads and never draws: link definitions, footnotes and the cells past the header of a table. */
function withLost(node: TextNode): TextNode[] {
  switch (node.type) {
    case 'definition':
      // The definition stays too, because the links that name it need it.
      return [paragraph(`[${node.label}]: ${address(node)}`), node];
    case 'footnoteDefinition':
      return [paragraph(`[^${node.label}]:`), ...(node.children ?? [])];
    case 'footnoteReference':
      return [words(`[^${node.label}]`)];
    case 'table': {
      const columns = Math.max(...(node.children ?? []).map(row => row.children?.length ?? 0));
      return [{ ...node, align: Array.from({ length: columns }, (_, index) => node.align?.[index] ?? null) }];
    }
    default:
      return [node];
  }
}

/** What the page shows only on a click or not at all: where a link goes, and the words after the fence of a code block. */
function withAddresses(node: TextNode): TextNode[] {
  if (node.type === 'code' && node.lang) return [paragraph([node.lang, node.meta].filter(Boolean).join(' ')), node];
  const isPlain = node.type === 'link' && !node.title && textOf(node) === node.url;
  if ((node.type === 'link' || node.type === 'image') && !isPlain) return [node, words(` (${address(node)})`)];
  return [node];
}

function complete(node: TextNode, isDecision: boolean): TextNode {
  if (!node.children) return node;
  const children = node.children
    .map(child => complete(child, isDecision))
    .flatMap(withLost)
    .flatMap(child => isDecision ? withAddresses(child) : [child]);
  return { ...node, children };
}

/**
 * A remark plugin that leaves no word of a text undrawn. The text comes from a ticket anyone could write and goes to an
 * agent, so what Markdown hides from the reader must be on the page. In a decision, so must every address.
 */
export function everyWord({ isDecision }: { isDecision: boolean }) {
  return (tree: TextNode) => complete(tree, isDecision);
}
