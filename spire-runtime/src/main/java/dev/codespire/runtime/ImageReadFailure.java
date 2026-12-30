package dev.codespire.runtime;

import java.util.Objects;

/** Safe facts about an image lookup. No address, response text or underlying exception crosses this boundary. */
public final class ImageReadFailure extends IllegalStateException {

    public enum Category {
        TRANSPORT, TIMEOUT, ACCESS, NOT_FOUND, HTTP, INVALID_DATA, DIGEST, SIZE, REDIRECT, INTERRUPTED, UNKNOWN
    }

    private final Category category;
    private final Integer status;

    public ImageReadFailure(Category category, Integer status) {
        super(Objects.requireNonNull(category).name());
        this.category = category;
        this.status = status;
    }

    public Category category() {
        return category;
    }

    /** Null when the request did not receive response headers. */
    public Integer status() {
        return status;
    }
}
