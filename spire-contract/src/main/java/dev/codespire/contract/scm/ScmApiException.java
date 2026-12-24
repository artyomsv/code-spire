package dev.codespire.contract.scm;

/**
 * Provider-neutral shape of a failed SCM API call, implemented by every
 * adapter's exception type. Workers classify failures against this interface
 * instead of a concrete provider: 404 on a diff means the commit was
 * force-pushed away (abandon quietly), 429/5xx are transient (retryable).
 */
public interface ScmApiException {

    /** The HTTP status of the failed call. */
    int status();

    /** What failed, in a few words safe to show an operator: never a part of the forge's response. */
    default String reason() {
        return "HTTP " + status();
    }

    default boolean isNotFound() {
        return status() == 404;
    }

    /** A definite refusal of a content write. Retrying the same payload will not help. */
    default boolean isContentCreationLimited() {
        return false;
    }

    default boolean isRateLimited() {
        return status() == 429;
    }

    /**
     * The provider refused our credential outright — terminal until an operator rotates it,
     * and worth telling the operator about rather than burying in a failed review.
     *
     * <p>Deliberately 401-only by default. At least one provider answers 403 for rate limiting
     * as well as for permission denial, so treating 403 as a dead credential would report a
     * throttled repo as a broken token. An adapter that can distinguish its own 403s overrides.
     */
    default boolean isUnauthorized() {
        return status() == 401;
    }

    /**
     * Asking again gives the same answer until a person changes the access: the credential was refused, it has no
     * permission, or what was asked for is not there. A rate limit is not one, whatever its status.
     */
    default boolean isLastingRefusal() {
        return !isRateLimited() && (isUnauthorized() || isNotFound() || status() == 403);
    }

    /**
     * The provider refused to produce the diff because it is too large — terminal, since
     * retrying cannot shrink the PR.
     *
     * <p>Which response means this is the adapter's business: one API answers a status code,
     * another reports oversize as data on the diff itself (and so never reports it here).
     * Callers ask this instead of matching a status they would have to know a provider to
     * interpret.
     */
    default boolean isDiffTooLarge() {
        return false;
    }

    /** Seconds the provider asked us to wait (Retry-After); null when unknown. */
    default Integer retryAfterSeconds() {
        return null;
    }
}
