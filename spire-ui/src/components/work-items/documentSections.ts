export interface DocumentSection {
  title: string;
  body: string;
}

interface Heading {
  line: number;
  level: number;
  title: string;
}

const FENCE = /^ {0,3}(`{3,}|~{3,})(.*)$/;
const HEADING = /^ {0,3}(#{1,6})(?:[ \t]+(.*))?$/;

/** The lines that are not in a fenced block: a `#` or a `-` in one is code, not a heading or a list item. */
function linesOutsideFences(lines: string[]): { index: number; line: string }[] {
  const outside: { index: number; line: string }[] = [];
  let fence: string | null = null;
  lines.forEach((line, index) => {
    const mark = FENCE.exec(line);
    if (fence !== null) {
      if (mark && mark[1].startsWith(fence) && mark[2].trim() === '') fence = null;
    } else if (mark) {
      fence = mark[1];
    } else {
      outside.push({ index, line });
    }
  });
  return outside;
}

function headingsOf(lines: string[]): Heading[] {
  return linesOutsideFences(lines).flatMap(({ index, line }) => {
    const heading = HEADING.exec(line);
    return heading ? [{ line: index, level: heading[1].length, title: (heading[2] ?? '').replace(/(^|[ \t])#+[ \t]*$/, '').trim() }] : [];
  });
}

/**
 * The level to cut at: the highest one the text uses. One heading alone above all the others is the title of the text,
 * so the level under it is used and the title stays in the introduction.
 */
function cutLevel(headings: Heading[]): number {
  const top = Math.min(...headings.map(heading => heading.level));
  const isTitle = headings[0].level === top && headings.filter(heading => heading.level === top).length === 1;
  const below = headings.filter(heading => heading.level > top).map(heading => heading.level);
  return isTitle && below.length > 1 ? Math.min(...below) : top;
}

/** A Markdown text cut at its headings. Nothing is dropped: the introduction, titles and bodies hold every line. */
export function documentSections(markdown: string): { intro: string; sections: DocumentSection[] } {
  const lines = markdown.split(/\r?\n/);
  const headings = headingsOf(lines);
  if (headings.length === 0) return { intro: markdown, sections: [] };
  const level = cutLevel(headings);
  const cuts = headings.filter(heading => heading.level === level);
  return {
    intro: lines.slice(0, cuts[0].line).join('\n'),
    sections: cuts.map((cut, index) => ({ title: cut.title, body: lines.slice(cut.line + 1, cuts[index + 1]?.line).join('\n') })),
  };
}

/** The first part with this title, in any case. */
export const sectionNamed = (sections: DocumentSection[], name: string): DocumentSection | undefined =>
  sections.find(section => section.title.toLowerCase() === name);

export interface ListParts {
  before: string;
  items: string[];
  after: string;
}

const ITEM = /^([ \t]*)((?:[-*+]|\d+[.)])[ \t]+)(.*)$/;

/** How far to the right a text starts, with a tab up to the next column that is a multiple of four. */
const columnsOf = (blanks: string) => [...blanks].reduce((column, blank) => blank === '\t' ? column + 4 - column % 4 : column + 1, 0);
const indentOf = (line: string) => columnsOf(line.slice(0, line.length - line.trimStart().length));

const isBlank = (line: string | undefined) => line === undefined || line.trim() === '';

/** Where the list that starts at `first` ends: at a line that is not indented and is not only the rest of an item. */
function endOfList(lines: string[], first: number, starts: ReadonlySet<number>): number {
  for (let index = first + 1; index < lines.length; index += 1) {
    const line = lines[index];
    if (isBlank(line) || starts.has(index) || indentOf(line) >= 2) continue;
    if (isBlank(lines[index - 1]) || HEADING.test(line) || FENCE.test(line)) return index;
  }
  return lines.length;
}

/** The line with at most `width` of its leading blanks removed. */
const outdented = (line: string, width: number) => line.slice(Math.min(width, line.length - line.trimStart().length));

/** The first list of a text as its items, with the text before and after it. Null for a text without a list. */
export function listParts(markdown: string): ListParts | null {
  const lines = markdown.split(/\r?\n/);
  const marks = linesOutsideFences(lines).flatMap(({ index, line }) => {
    const item = ITEM.exec(line);
    return item ? [{ index, indent: columnsOf(item[1]) }] : [];
  });
  if (marks.length === 0) return null;
  // An item inside another one belongs to it.
  const starts = marks.filter(({ indent }) => indent < marks[0].indent + 2).map(({ index }) => index);
  const end = endOfList(lines, starts[0], new Set(starts));
  const own = starts.filter(index => index < end);
  return {
    before: lines.slice(0, own[0]).join('\n'),
    items: own.map((start, position) => {
      const [first, ...rest] = lines.slice(start, own[position + 1] ?? end);
      const [, indent, mark, text] = ITEM.exec(first) ?? ['', '', '', first];
      return [text, ...rest.map(line => outdented(line, indent.length + mark.length))].join('\n').trimEnd();
    }),
    after: lines.slice(end).join('\n'),
  };
}

const NOTHING = /^\s*(?:[-*+]\s+)?(?:none|n\/a|no open questions)\.?\s*$/i;

/** Whether the writer filled in a part only to say that there is nothing in it. */
export const saysNothing = (body: string) => body.trim() === '' || NOTHING.test(body);
