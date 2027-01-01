package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import dev.codespire.runtime.ImagePull;
import dev.codespire.runtime.PublisherImages.Fetch;
import dev.codespire.runtime.PublisherImages.Presence;
import dev.codespire.runtime.RegistryCredential;

import java.time.Duration;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Gets the image of a check before its container is made. An image that the unit's own login is for is pulled with that
 * login, and every other one as before, with the login of the deployment, also when both are on one host. The login goes into the pull command alone.
 *
 * <p>Nothing here names an image, a login or the answer of a registry: the caller gets one word.
 */
final class DockerCheckImages {
    enum Answer {
        HERE,
        /** There is no such image, or its registry refused it or did not answer in time. */
        UNAVAILABLE,
        /** The time limit of the verify passed first. */
        OUT_OF_TIME,
        /** The daemon could not say, or this worker stops. That says nothing of the image. */
        UNKNOWN
    }

    /** What the daemon calls an image of its own. It is in no registry, and a pull would ask Docker Hub for a name. */
    private static final Pattern IMAGE_ID = Pattern.compile("sha256:[0-9a-f]{64}");

    private final DockerImages ofTheDeployment;
    private final DockerImages ofTheUnit;
    private final Set<String> imagesOfTheUnit;

    /**
     * @param deployment the deployment's login, or null
     * @param unit the unit's own login and the images it is for, or null
     */
    DockerCheckImages(DockerClient client, RegistryCredential deployment, ImagePull unit) {
        this.ofTheDeployment = new DockerImages(client, deployment);
        this.ofTheUnit = new DockerImages(client, unit == null ? null : unit.login());
        this.imagesOfTheUnit = unit == null ? Set.of() : unit.images();
    }

    /** @param deadline of the whole verify, on the clock of {@link System#nanoTime()} */
    Answer fetch(String image, long deadline) {
        if (IMAGE_ID.matcher(image).matches()) {
            return answerOf(ofTheDeployment.inspectPublisherImage(image));
        }
        Duration left = Duration.ofNanos(deadline - System.nanoTime());
        if (!left.isPositive()) {
            return Answer.OUT_OF_TIME;
        }
        boolean isShort = left.compareTo(DockerImages.PULL_TIMEOUT) < 0;
        Fetch fetched = loginFor(image).fetch(image, isShort ? left : DockerImages.PULL_TIMEOUT);
        return switch (fetched) {
            case READY -> Answer.HERE;
            case PULL_FAILED, STILL_MISSING -> Answer.UNAVAILABLE;
            case TIMED_OUT -> isShort ? Answer.OUT_OF_TIME : Answer.UNAVAILABLE;
            case INSPECTION_FAILED, INTERRUPTED -> Answer.UNKNOWN;
        };
    }

    private DockerImages loginFor(String image) {
        return imagesOfTheUnit.contains(image) ? ofTheUnit : ofTheDeployment;
    }

    private static Answer answerOf(Presence presence) {
        return switch (presence) {
            case PRESENT -> Answer.HERE;
            case ABSENT -> Answer.UNAVAILABLE;
            case INSPECTION_FAILED -> Answer.UNKNOWN;
        };
    }
}
