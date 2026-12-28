/** A code span, whole, a run of white space, or one character. A backtick that never closes is only a character. */
const TOKEN = /(`+)(?!`)[\s\S]*?[^`]\1(?!`)|\s+|[\s\S]/gu;
const ENDS = /[.!?][)"'”*\]]*$/;
/** These end with a full stop in the middle of a sentence. */
const SHORT = /(?:^|[\s(])(?:e\.g|i\.e|etc|vs|cf|approx|no)\.$/i;
const STARTS = /^[\p{Lu}\d`]/u;

/**
 * A paragraph as its sentences, for a reader who scans. It cuts only where a sentence clearly ends, never inside a code
 * span, and changes no word. White space becomes one space, except in a code span, where each one counts.
 */
export function sentences(text: string): string[] {
  const whole = text.trim();
  const parts: string[] = [];
  let part = '';
  for (const match of whole.matchAll(TOKEN)) {
    const isSpace = match[0].trim() === '';
    const next = match.index + match[0].length;
    if (isSpace && ENDS.test(part.slice(-6)) && !SHORT.test(part.slice(-9)) && STARTS.test(whole.slice(next, next + 2))) {
      parts.push(part);
      part = '';
    } else {
      part += isSpace ? ' ' : match[0];
    }
  }
  return part ? [...parts, part] : parts;
}

/** A list, a heading, a table, a quote, a fenced block or a second paragraph: the writer gave the text a form of its own. */
const HAS_FORM = /^\s*(?:[-*+>|]\s|\d+[.)]\s|#{1,6}\s|`{3}|~{3}|\|)|\n[ \t]*\r?\n/m;
/** Emphasis, a link or a list inside the line can hold the end of a sentence, and a cut there would break it. */
const HAS_MARKS = /\*|__|~~|\]\(|(?:^|\s)_|(?:^|\s)\d+[.)]\s/;
const BOLD = /\*\*(?=[^\s*])[^*]*[^\s*]\*\*/g;
const CODE_SPAN = /(`+)(?!`)[\s\S]*?[^`]\1(?!`)/g;

/** Whether nothing but whole bold words is marked: a cut inside bold words leaves a mark behind. */
const isPlain = (text: string) => !HAS_MARKS.test(text.replace(CODE_SPAN, '').replace(BOLD, ''));

/** The sentences of one long paragraph; empty when the text has a form of its own that a cut would break. */
export function pointsOf(text: string): string[] {
  if (HAS_FORM.test(text.trim()) || !isPlain(text)) return [];
  const parts = sentences(text);
  return parts.every(isPlain) ? parts : [];
}
