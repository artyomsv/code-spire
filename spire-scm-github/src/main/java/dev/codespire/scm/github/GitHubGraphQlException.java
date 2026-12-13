package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Set;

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

    private final boolean refusal;

    GitHubGraphQlException(String path, JsonNode errors) {
        super(200, "POST", path, "GraphQL errors: " + errors, anyRateLimited(errors), null);
        this.refusal = allRefusals(errors);
    }

    /** Whether every error is a refusal, so asking again gives the same answer. */
    boolean isRefusal() {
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
        for (JsonNode error : errors) {
            boolean refused = REFUSALS.contains(error.path("type").asText(""))
                    || UNKNOWN_FIELD.equals(error.path("extensions").path("code").asText(""));
            if (!refused) return false;
        }
        return true;
    }
}
