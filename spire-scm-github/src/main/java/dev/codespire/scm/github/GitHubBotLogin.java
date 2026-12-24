package dev.codespire.scm.github;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;

/** The bot's own login: the one the registry gave, else what GitHub says about the token. */
final class GitHubBotLogin {

    private static final System.Logger LOG = System.getLogger(GitHubBotLogin.class.getName());

    private static final Duration LIMIT = Duration.ofSeconds(10);

    private final GitHubClient client;
    private final String brokered;

    GitHubBotLogin(GitHubClient client, String brokered) {
        this.client = client;
        this.brokered = brokered == null || brokered.isBlank() ? null : brokered;
    }

    /**
     * Best-effort, used to label the bot's OWN turns in the follow-up prompt. A transient GitHub failure here (e.g. a
     * 503) must not sink the whole reply, so it degrades to "" — the conversation is still answered, the prompt just
     * doesn't distinguish the bot's prior messages.
     */
    String orEmpty() {
        if (brokered != null) {
            return brokered; // brokered from the registry — no per-fetch lookup needed
        }
        try {
            return client.getJson("/user").path("login").asText("");
        } catch (RuntimeException transientFailure) {
            LOG.log(System.Logger.Level.WARNING, "the bot's login could not be read, so its messages will not be"
                    + " attributed to it: " + reason(transientFailure));
            return "";
        }
    }

    /**
     * For the look-up of a posted review, where "unknown" would read as "no review" and post a second one
     * (artyomsv/code-spire#727). So an answer without a login, or a failure that may pass, fails the whole read; only a
     * token that GitHub will never tell its login leaves it unknown.
     */
    String toFindReviews() {
        if (brokered != null) {
            return brokered;
        }
        try {
            String login = read();
            if (login.isBlank()) {
                throw new UncheckedIOException(new IOException("GitHub answered GET /user without a login"));
            }
            return login;
        } catch (GitHubApiException refused) {
            if (!refused.isLastingRefusal()) {
                throw refused;
            }
            LOG.log(System.Logger.Level.WARNING, "the token may not read its own login, so an earlier post of this"
                    + " review cannot be found: " + refused.reason());
            return "";
        }
    }

    /** For the look-up only. From the configured forge: a name from another host would miss the bot's own review. */
    private String read() {
        return TimedCall.within(LIMIT, "GET /user", () -> client.getIdentityJson("/user")).path("login").asText("");
    }

    /** Never the message: it can hold a part of the forge's answer. */
    private static String reason(RuntimeException failure) {
        return failure instanceof GitHubApiException api ? api.reason() : failure.getClass().getSimpleName();
    }
}
