package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.async.ResultCallbackTemplate;
import com.github.dockerjava.api.command.PullImageCmd;
import com.github.dockerjava.api.command.PullImageResultCallback;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AuthConfig;
import com.github.dockerjava.api.model.PullResponseItem;
import com.github.dockerjava.core.NameParser;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.RegistryCredential;

import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** Local image operations shared by unit creation and stored publication. */
final class DockerImages implements PublisherImages {
    /**
     * The one spelling every Docker Hub reference is normalised to before matching.
     *
     * <p>An internal key, not a claim about what the registry protocol expects -- docker-java
     * itself declares {@code AuthConfig.DEFAULT_SERVER_ADDRESS} as
     * {@code https://index.docker.io/v1/}, so an earlier version of this comment was simply wrong.
     * What matters here is that both sides of the comparison go through
     * {@link #registryHostOf}, so the value is arbitrary as long as it is used consistently.
     */
    static final String DOCKER_HUB = "registry-1.docker.io";

    /**
     * Every spelling of Docker Hub a reference or an operator can carry.
     *
     * <p>Without this, {@code acme/private} and {@code docker.io/acme/private} -- the same image --
     * matched different registries, so an operator writing the fully qualified form (which is what
     * registry-agnostic tooling emits, and what a digest pin looks like) got a silent ANONYMOUS
     * pull and a not-found. Configuring {@code docker.io}, which is what {@code docker login}
     * accepts, broke the bare form instead. Both are the failure this matching exists to prevent.
     */
    private static final java.util.Set<String> DOCKER_HUB_ALIASES =
            java.util.Set.of("docker.io", "index.docker.io", "registry-1.docker.io");

    /** A registry pull of an agent image with a toolchain in it; a stalled one must not hang a run. */
    static final Duration PULL_TIMEOUT = Duration.ofMinutes(10);

    private final DockerClient client;
    private final RegistryCredential registry;

    DockerImages(DockerClient client, RegistryCredential registry) {
        this.client = client;
        this.registry = registry;
    }

    private boolean present(String image) {
        try {
            client.inspectImageCmd(image).exec();
            return true;
        } catch (NotFoundException absent) {
            return false;
        }
    }

    @Override
    public Presence inspectPublisherImage(String image) {
        try {
            return present(image) ? Presence.PRESENT : Presence.ABSENT;
        } catch (RuntimeException fault) {
            return Presence.INSPECTION_FAILED;
        }
    }

    @Override
    public Fetch fetchPublisherImage(String image) {
        return fetch(image, PULL_TIMEOUT);
    }

    /** Nothing that the registry or the daemon said is carried or logged. */
    Fetch fetch(String image, Duration limit) {
        Presence local = inspectPublisherImage(image);
        if (local == Presence.PRESENT) return Fetch.READY;
        if (local == Presence.INSPECTION_FAILED) return Fetch.INSPECTION_FAILED;
        SafePull callback = new SafePull();
        try {
            if (!pull(image, callback, limit)) return Fetch.TIMED_OUT;
            if (callback.failed) return Fetch.PULL_FAILED;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Fetch.INTERRUPTED;
        } catch (RuntimeException fault) {
            return Fetch.PULL_FAILED;
        }
        return switch (inspectPublisherImage(image)) {
            case PRESENT -> Fetch.READY;
            case ABSENT -> Fetch.STILL_MISSING;
            case INSPECTION_FAILED -> Fetch.INSPECTION_FAILED;
        };
    }

    // docker-java's default error handler logs the throwable. Discard both transport errors
    // and streamed registry messages at the callback boundary.
    private static final class SafePull extends ResultCallback.Adapter<PullResponseItem> {
        private volatile boolean failed;

        @Override
        public void onNext(PullResponseItem item) {
            if (item.isErrorIndicated()) failed = true;
        }

        @Override
        public void onError(Throwable error) {
            failed = true;
            onComplete();
        }
    }

    /**
     * Pulls the image when the daemon does not hold it. An operator's agent image lives in a
     * registry and a digest-pinned reference (FR-F13) is the normal case, not a local tag — the
     * first CI run proved it, failing every unit with NotFound on a runner that had never seen
     * alpine. A digest reference is passed whole; a name:tag pair is split, because docker-java's
     * tag-less pull fetches every tag of the repository.
     */
    void ensureImage(String image) {
        if (present(image)) return;
        try {
            if (!pull(image, new PullImageResultCallback(), PULL_TIMEOUT)) {
                throw new IllegalStateException("Pulling image " + image + " did not complete within " + PULL_TIMEOUT);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted pulling image " + image, e);
        }
    }

    private boolean pull(String image, ResultCallbackTemplate<?, PullResponseItem> callback, Duration limit)
            throws InterruptedException {
        // At least a second: a shorter wait would end before the daemon can answer at all.
        return pullCommandFor(image).exec(callback).awaitCompletion(Math.max(1, limit.toSeconds()), TimeUnit.SECONDS);
    }

    /**
     * The pull command for this image, authenticated when a credential was issued for its registry.
     *
     * <p>Extracted so the ATTACHMENT is assertable without a daemon -- building a command opens no
     * socket. Deleting the {@code withAuthConfig} line used to break no test at all: {@code authFor}
     * could keep answering correctly for ever while nothing carried its answer to the pull, and the
     * only thing that would notice was a live private-registry pull nobody performs. The auth line
     * also sits after BOTH branches here, so "authenticated in one branch only" is inexpressible.
     */
    PullImageCmd pullCommandFor(String image) {
        PullImageCmd pull;
        if (image.contains("@")) {
            pull = client.pullImageCmd(image);
        } else {
            NameParser.ReposTag parsed = NameParser.parseRepositoryTag(image);
            pull = client.pullImageCmd(parsed.repos).withTag(parsed.tag.isEmpty() ? "latest" : parsed.tag);
        }
        authFor(image).ifPresent(pull::withAuthConfig);
        return pull;
    }

    /**
     * The credential for this image, or empty.
     *
     * <p>Matched on the registry HOST parsed from the reference, so a corporate password is
     * never presented to a registry it was not issued for. An unqualified reference
     * ({@code alpine:3.20}) is Docker Hub, so it matches only a credential configured for Hub.
     * Offering the credential to every pull would be simpler and would send it to whichever
     * public registry an operator happened to reference.
     */
    Optional<AuthConfig> authFor(String image) {
        if (registry == null) {
            return Optional.empty();
        }
        // Both sides through the same function, so a credential configured as "docker.io" and an
        // image written "index.docker.io/..." are the one registry they actually are. A raw
        // string compare here is how the two spellings drifted apart in the first place.
        String configured = registryHostOf(registry.registry() + "/x");
        if (!configured.equalsIgnoreCase(registryHostOf(image))) {
            return Optional.empty();
        }
        return Optional.of(new AuthConfig()
                // The daemon compares this with the host of the image, and knows Docker Hub by one old address only.
                .withRegistryAddress(registry.isForDockerHub() ? RegistryCredential.DOCKER_HUB_LOGIN : registry.registry())
                .withUsername(registry.username())
                .withPassword(registry.secret()));
    }

    /**
     * The registry host of an image reference, by the rule the daemon itself uses: the first
     * path segment is a registry only when it carries a dot or a colon, or is "localhost".
     * Without that rule {@code acme/app} would parse as the registry {@code acme}, and a
     * credential for a real host would never match anything.
     */
    static String registryHostOf(String image) {
        int slash = image.indexOf("/");
        if (slash < 0) {
            return DOCKER_HUB;
        }
        String first = image.substring(0, slash);
        boolean looksLikeHost = first.indexOf(".") >= 0 || first.indexOf(":") >= 0
                || first.equals("localhost");
        if (!looksLikeHost || DOCKER_HUB_ALIASES.contains(first.toLowerCase(Locale.ROOT))) {
            return DOCKER_HUB;
        }
        return first;
    }
}
