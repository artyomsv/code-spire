package dev.codespire.scm.github;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/** GitHub's own message from an error body; the whole detail when the body is not JSON. */
final class GitHubErrorMessage {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private GitHubErrorMessage() {
    }

    static String of(GitHubApiException failure) {
        String detail = failure.detail();
        if (detail == null || detail.isBlank()) return failure.getMessage();
        try {
            String message = MAPPER.readTree(detail).path("message").asText("");
            return message.isBlank() ? detail : message;
        } catch (JsonProcessingException notJson) {
            return detail;
        }
    }
}
