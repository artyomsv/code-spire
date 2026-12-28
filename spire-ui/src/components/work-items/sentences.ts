/** A code span, whole, or one character. A backtick that never closes is only a character. */
const TOKEN = /(`+)(?!`)[\s\S]*?[^`]\1(?!`)|[\s\S]/gu;
const ENDS = /[.!?][)"'”*\]]*$/;
/** These end with a full stop in the middle of a sentence. */
const SHORT = /(?:^|[\s(])(?:e\.g|i\.e|etc|vs|cf|approx|no)\.$/i;
const STARTS = /^[\p{Lu}\d`]/u;

/**
 * A paragraph as its sentences, for a reader who scans. It cuts only where a sentence clearly ends, never inside a code
 * span, and changes no word: the parts joined by a space are the text with its white space folded.
 */
export function sentences(text: string): string[] {
  const folded = text.trim().replace(/\s+/g, ' ');
  const parts: string[] = [];
  let part = '';
  for (const match of folded.matchAll(TOKEN)) {
    const isEnd = match[0] === ' ' && ENDS.test(part.slice(-6)) && !SHORT.test(part.slice(-9)) && STARTS.test(folded.slice(match.index + 1, match.index + 3));
    if (isEnd) {
      parts.push(part);
      part = '';
    } else {
      part += match[0];
    }
  }
  return part ? [...parts, part] : parts;
}
