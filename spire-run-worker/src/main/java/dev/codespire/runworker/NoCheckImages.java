package dev.codespire.runworker;

import java.util.Locale;

/** The images of the checks are not there, so no check may run. It names no image and holds no cause: see the log line. */
final class NoCheckImages extends RuntimeException {

    private static final long serialVersionUID = 1L;

    enum Why {
        /** An image could not be made, or this worker has no place for it. */
        UNAVAILABLE,
        /** The time limit of the verify passed first. */
        OUT_OF_TIME,
        /** The build was stopped, or the check is not this worker's any more. That says nothing of the images. */
        NOT_WANTED
    }

    private final Why why;

    NoCheckImages(Why why) {
        super("The images of the checks are not there: " + why.name().toLowerCase(Locale.ROOT), null, false, false);
        this.why = why;
    }

    Why why() {
        return why;
    }
}
