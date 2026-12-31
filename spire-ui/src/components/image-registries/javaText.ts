/*
 * White space as Java's String.strip and String.isBlank know it, which is how TypedRegistry on the server cleans what a
 * person typed. JavaScript's trim differs at both ends: it also takes off the no-break spaces (U+00A0, U+2007, U+202F) and
 * U+FEFF, and it keeps U+001C to U+001F. Two answers would make the page keep a saved secret that the server refuses.
 */
const WHITE_SPACE = new Set([
  ...'\t\n\u000b\f\r\u001c\u001d\u001e\u001f \u1680\u2028\u2029\u205f\u3000',
  ...'\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2008\u2009\u200a',
]);

export function strip(text: string): string {
  let from = 0;
  let to = text.length;
  while (from < to && WHITE_SPACE.has(text[from])) from++;
  while (to > from && WHITE_SPACE.has(text[to - 1])) to--;
  return text.slice(from, to);
}

export const isBlank = (text: string): boolean => strip(text) === '';
