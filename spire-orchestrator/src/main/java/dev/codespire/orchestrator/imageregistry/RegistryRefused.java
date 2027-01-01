package dev.codespire.orchestrator.imageregistry;

/** A request that changes nothing. The page has a sentence for each reason, so the message is the reason alone. */
final class RegistryRefused extends RuntimeException {

    static final String NOT_HTTPS = "registry_not_https";

    static final String ADDRESS_HAS_PATH = "registry_address_has_path";

    static final String ADDRESS_INVALID = "registry_address_invalid";

    static final String PATH_INVALID = "registry_path_invalid";

    /** Docker Hub has no image without an account in its name. */
    static final String PATH_REQUIRED = "registry_path_required";

    static final String USERNAME_INVALID = "registry_username_invalid";

    static final String SECRET_REQUIRED = "registry_secret_required";

    static final String REVISION_REQUIRED = "registry_revision_required";

    /** Somebody saved the registry after it was read. */
    static final String CHANGED = "registry_changed";

    /** Another row has this address and path. */
    static final String EXISTS = "registry_exists";

    static final String UNKNOWN = "registry_unknown";

    private static final long serialVersionUID = 1L;

    RegistryRefused(String reason) {
        super(reason);
    }

    String reason() {
        return getMessage();
    }
}
