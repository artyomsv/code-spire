package dev.codespire.orchestrator.web;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;

/**
 * A search text as an {@code ILIKE ... ESCAPE '\'} pattern that matches it anywhere, as plain text: a person who types
 * {@code 50%} means the two characters, not "50 and anything".
 */
public final class LikePattern {

    public static final int MAX_LENGTH = 200;
    static final String REFUSAL = "Search for at most " + MAX_LENGTH + " characters";

    private LikePattern() {
    }

    public static String contains(String text) {
        requireShort(text);
        StringBuilder pattern = new StringBuilder(text.length() + 2).append('%');
        for (char c : text.toCharArray()) {
            if (c == '\\' || c == '%' || c == '_') {
                pattern.append('\\');
            }
            pattern.append(c);
        }
        return pattern.append('%').toString();
    }

    /** The one limit of every search text; the refusal does not repeat the text. */
    static void requireShort(String text) {
        if (text.length() > MAX_LENGTH) {
            throw new BadRequestException(Response.status(Response.Status.BAD_REQUEST).entity(REFUSAL).build());
        }
    }
}
