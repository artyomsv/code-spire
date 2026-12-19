package dev.codespire.runtime.k8s;

/**
 * A late publisher's log reached its bound, so its last lines, which are its answer, may be missing. It is not a failed
 * read: a read that failed may be tried again, and this one gives the same answer every time. Its own type keeps the
 * orphan watchdog from taking it for "try again at the next sweep" (artyomsv/code-spire#610).
 */
final class CutLogException extends RuntimeException {

    CutLogException(String message) {
        super(message, null, false, true);
    }
}
