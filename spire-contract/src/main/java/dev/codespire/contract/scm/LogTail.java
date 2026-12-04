package dev.codespire.contract.scm;

/**
 * The end of a CI check's log, as far as the reviewer read it (review quality increment 6a).
 *
 * @param text       the last bytes read, as text
 * @param reachedEnd true when the read reached the log's real end; false when a size cap stopped it first, so the text
 *                   is from the middle of the log and must not be shown as its end (review of PR #493)
 */
public record LogTail(String text, boolean reachedEnd) {
}
