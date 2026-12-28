/** Quotes and list items inside each other on one line, with no text between them. */
const NESTED_MARKS = /^(?:[ \t]*(?:>|[-*+][ \t]|\d+[.)][ \t])){60}/m;
const LONG_RUN = /[*_~]{200}/;
const OPENED_EMPHASIS = /(?:^|\s)[*_~]+(?=\S)/g;
/** Far more than a specification or a step of a plan has. The parser compares each one with all the others. */
const MAX_OPENED = 300;

/**
 * False for a text that would keep the Markdown parser busy for many seconds, and the page with it. The text comes
 * from a ticket anyone could write, so this is asked before the parser sees it. Measured 2026-12-28 on texts of 16 KiB.
 */
export function isDrawable(text: string): boolean {
  const opened = Math.max(text.split('[').length - 1, text.match(OPENED_EMPHASIS)?.length ?? 0);
  return opened <= MAX_OPENED && !NESTED_MARKS.test(text) && !LONG_RUN.test(text);
}
