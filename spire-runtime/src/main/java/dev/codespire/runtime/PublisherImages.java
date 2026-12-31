package dev.codespire.runtime;

/**
 * Optional capability on the host that publishes a stored build. Both operations take only
 * the held publisher's exact image reference. Neither can start a publisher or authorize a push.
 */
public interface PublisherImages {
    /** Local creation lost the image before a container was made. No start was attempted. */
    final class Missing extends RuntimeException {
        public Missing() {
            super("The publisher image is no longer on this host");
        }
    }

    enum Presence { PRESENT, ABSENT, INSPECTION_FAILED }

    /** Safe to retain across permits. No exception, registry response or credential crosses this boundary. */
    enum Fetch { READY, PULL_FAILED, TIMED_OUT, STILL_MISSING, INSPECTION_FAILED, INTERRUPTED }

    /** Local only. A runtime fault must never be taken as evidence that an image is absent. */
    Presence inspectPublisherImage(String image);

    /** Blocking, bounded pull if still absent. READY requires local inspection of the requested reference. */
    Fetch fetchPublisherImage(String image);
}
