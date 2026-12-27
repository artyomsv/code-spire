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

/** The headings of a Markdown text; a `#` inside a fenced block is code, not a heading. */
function headingsOf(lines: string[]): Heading[] {
  const headings: Heading[] = [];
  let fence: string | null = null;
  lines.forEach((line, index) => {
    const mark = FENCE.exec(line);
    if (fence !== null) {
      if (mark && mark[1].startsWith(fence) && mark[2].trim() === '') fence = null;
    } else if (mark) {
      fence = mark[1];
    } else {
      const heading = HEADING.exec(line);
      if (heading) headings.push({ line: index, level: heading[1].length, title: (heading[2] ?? '').replace(/(^|[ \t])#+[ \t]*$/, '').trim() });
    }
  });
  return headings;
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
