package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.NotFoundException;
import dev.codespire.runtime.LocalImages;
import dev.codespire.runtime.RuntimeCallFailedException;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The images in the store of this daemon. A loaded image has no registry digest, so its image id names it, and only this
 * daemon can run that id.
 *
 * <p>The daemon's own words are never carried: what failed is named here.
 */
final class DockerLocalImages implements LocalImages {
    /** A name with a tag and no registry. Without a tag the daemon would look for "latest". */
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]*:[A-Za-z0-9_][A-Za-z0-9._-]*");

    private final DockerClient client;

    DockerLocalImages(DockerClient client) {
        this.client = client;
    }

    @Override
    public Optional<String> find(String key) {
        requireName(key);
        try {
            return Optional.of(client.inspectImageCmd(key).exec().getId());
        } catch (NotFoundException absent) {
            return Optional.empty();
        } catch (RuntimeException fault) {
            throw new RuntimeCallFailedException("the daemon could not say whether it has the image " + key);
        }
    }

    @Override
    public String load(String key, Consumer<OutputStream> archive, Duration limit) {
        requireName(key);
        try (ArchiveLoad load = new ArchiveLoad(key, limit)) {
            load.run(client, archive);
        } catch (IOException unconnected) {
            throw new RuntimeCallFailedException("the archive of the image " + key + " could not be sent to the daemon");
        }
        return find(key).orElseThrow(() -> new RuntimeCallFailedException(
                "the daemon took an archive that has no image " + key));
    }

    @Override
    public String os() {
        return asked(() -> client.versionCmd().exec().getOperatingSystem());
    }

    @Override
    public String arch() {
        return asked(() -> client.versionCmd().exec().getArch());
    }

    private static String asked(Supplier<String> question) {
        String answer;
        try {
            answer = question.get();
        } catch (RuntimeException fault) {
            throw new RuntimeCallFailedException("the daemon could not say for which platform it runs images");
        }
        if (answer == null || answer.isBlank()) {
            throw new RuntimeCallFailedException("the daemon did not say for which platform it runs images");
        }
        return answer;
    }

    private static void requireName(String key) {
        if (!NAME.matcher(key).matches()) {
            throw new IllegalArgumentException("a local image is asked for by its name and its tag, with no registry");
        }
    }
}
