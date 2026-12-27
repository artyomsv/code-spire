package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A GraphQL answer that carried {@code errors}. GitHub sends it with HTTP 200, so the status says nothing: the error
 * types tell a refusal (the token may not read this, or the server does not know the field) from a fault that a later
 * read can get past.
 */
final class GitHubGraphQlException extends GitHubApiException {

    private static final String RATE_LIMITED = "RATE_LIMITED";
    private static final Set<String> REFUSALS = Set.of("FORBIDDEN", "INSUFFICIENT_SCOPES");
    /** An older GitHub Enterprise Server names an unknown field in the error's extensions, with no type. */
    private static final String UNKNOWN_FIELD = "undefinedField";

    /** GitHub's error types are upper-case words; anything else stays out of what an operator is shown. */
    private static final Pattern TYPE = Pattern.compile("[A-Z][A-Z_]{0,59}");

    private final boolean refusal;
    private final String reason;
    private final transient JsonNode answer;

    /**
     * The message names the error's type only: callers log it, and the answer's text is not ours to vouch for.
     *
     * @param answer the whole answer, its {@code errors} and what it has of {@code data}
     */
    GitHubGraphQlException(String path, JsonNode answer) {
        super(200, "POST", path, reasonOf(deciding(answer.path("errors"))), anyRateLimited(answer.path("errors")), null);
        this.refusal = allRefusals(answer.path("errors"));
        this.reason = reasonOf(deciding(answer.path("errors")));
        this.answer = answer;
    }

    /**
     * The answer's {@code data} when each error names a place at or below {@code field}, so everything beside that field
     * was answered. Empty when an error names another place or none, as a rate limit does.
     */
    Optional<JsonNode> dataBeside(List<String> field) {
        JsonNode errors = answer.path("errors");
        if (!errors.isArray()) return Optional.empty();
        for (JsonNode error : errors) {
            if (!isWithin(error.path("path"), field)) return Optional.empty();
        }
        return Optional.of(answer.path("data"));
    }

    private static boolean isWithin(JsonNode place, List<String> field) {
        for (int step = 0; step < field.size(); step++) {
            if (!field.get(step).equals(place.path(step).asText(""))) return false;
        }
        return true;
    }

    /** The error that decides what happens next: the first that is no refusal, else the first. */
    private static JsonNode deciding(JsonNode errors) {
        for (JsonNode error : errors) {
            if (!refused(error)) return error;
        }
        return errors.path(0);
    }

    private static String reasonOf(JsonNode error) {
        String type = error.path("type").asText("");
        return TYPE.matcher(type).matches() ? "GraphQL " + type : "GraphQL error";
    }

    /** The deciding error's type: its HTTP status is 200, which explains nothing. */
    @Override
    public String reason() {
        return reason;
    }

    /** Whether every error is a refusal, so asking again gives the same answer. */
    boolean isRefusal() {
        return refusal;
    }

    /** The status is 200 for a refusal too, so the errors decide. */
    @Override
    public boolean isLastingRefusal() {
        return refusal;
    }

    private static boolean anyRateLimited(JsonNode errors) {
        boolean limited = false;
        for (JsonNode error : errors) {
            limited |= RATE_LIMITED.equals(error.path("type").asText(""));
        }
        return limited;
    }

    private static boolean allRefusals(JsonNode errors) {
        if (!errors.isArray()) return false;
        for (JsonNode error : errors) {
            if (!refused(error)) return false;
        }
        return true;
    }

    private static boolean refused(JsonNode error) {
        return REFUSALS.contains(error.path("type").asText(""))
                || UNKNOWN_FIELD.equals(error.path("extensions").path("code").asText(""));
    }
}
