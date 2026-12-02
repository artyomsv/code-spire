package dev.codespire.orchestrator.web;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;

/**
 * One page of a dashboard list: where it starts and how many rows it holds. Every list endpoint reads it the same way
 * (spire-ui/docs/WIDGETS.md, "A long list").
 *
 * <p>The numbers arrive as text and are parsed here, because a JAX-RS {@code int} parameter answers 404 on
 * {@code ?limit=abc}; a bad value is a 400 with a sentence, never quietly clamped.
 */
public record PageParams(int offset, int limit) {

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 200;
    static final String REFUSAL = "Use a whole offset of 0 or more and a limit from 1 to " + MAX_LIMIT;

    public PageParams {
        if (offset < 0 || limit < 1 || limit > MAX_LIMIT) {
            throw refused();
        }
    }

    /** The page a request names; a missing or blank value means the first page of {@value #DEFAULT_LIMIT}. */
    public static PageParams parse(String offset, String limit) {
        return new PageParams(number(offset, 0), number(limit, DEFAULT_LIMIT));
    }

    private static int number(String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException notAWholeNumber) {
            throw refused();
        }
    }

    private static BadRequestException refused() {
        return new BadRequestException(Response.status(Response.Status.BAD_REQUEST).entity(REFUSAL).build());
    }
}
