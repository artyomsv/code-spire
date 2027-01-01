package dev.codespire.imagestore;

import java.io.InterruptedIOException;
import java.util.Locale;

/**
 * An image was not made or saved. It holds the {@link ImageStoreFault} and nothing else. The failure of the client library
 * is left out on purpose, as the cause and as a suppressed one: its text can hold the called address or the answer.
 */
public final class ImageStoreException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final ImageStoreFault fault;

    public ImageStoreException(ImageStoreFault fault) {
        super("The image store call failed: " + fault.name().toLowerCase(Locale.ROOT), null, false, true);
        this.fault = fault;
    }

    /** Gives a failure of the client library its one name. */
    static ImageStoreException of(Exception failure) {
        // The client says "interrupted" for a stopped caller and for a passed limit, so the thread is asked first.
        if (Thread.currentThread().isInterrupted()) {
            return new ImageStoreException(ImageStoreFault.STOPPED);
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof GuardedDns.ForbiddenAddressException) {
                return new ImageStoreException(ImageStoreFault.FORBIDDEN_ADDRESS);
            }
            if (cause instanceof InterruptedIOException) {
                return new ImageStoreException(ImageStoreFault.TIMED_OUT);
            }
        }
        return new ImageStoreException(ImageStoreFault.UNREACHABLE);
    }

    public ImageStoreFault fault() {
        return fault;
    }
}
