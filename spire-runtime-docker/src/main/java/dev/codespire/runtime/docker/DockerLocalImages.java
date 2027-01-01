package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.LoadResponseItem;
import dev.codespire.runtime.LocalImages;
import dev.codespire.runtime.RuntimeCallFailedException;

import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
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
    /** How long the daemon may unpack an archive after its last byte. */
    private static final Duration UNPACK = Duration.ofMinutes(10);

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

    /**
     * The daemon reads in a thread of the Docker client while the caller writes, so the archive is never whole in memory. A
     * failed archive ends that read with an error and not with an end: the daemon must not take a part of it for a whole.
     */
    @Override
    public String load(String key, Consumer<OutputStream> archive) {
        requireName(key);
        try (ArchivePipe pipe = new ArchivePipe()) {
            Answer answer = new Answer(pipe);
            client.loadImageAsyncCmd(pipe.input()).exec(answer);
            send(archive, pipe, answer);
            awaitTaken(key, answer);
        } catch (IOException unconnected) {
            throw new RuntimeCallFailedException("the archive of the image " + key + " could not be sent to the daemon");
        }
        return find(key).orElseThrow(() -> new RuntimeCallFailedException(
                "the daemon took an archive that has no image " + key));
    }

    private static void send(Consumer<OutputStream> archive, ArchivePipe pipe, Answer answer) throws IOException {
        try {
            archive.accept(pipe.output());
        } catch (RuntimeException failed) {
            if (answer.refused) {
                // The daemon ended the transfer first, and the archive only saw its reader go.
                return;
            }
            throw failed;
        }
        pipe.finish();
    }

    private static void awaitTaken(String key, Answer answer) {
        boolean ended;
        try {
            ended = answer.awaitCompletion(UNPACK.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RuntimeCallFailedException("interrupted while the daemon took the image " + key);
        }
        if (!ended || answer.refused) {
            throw new RuntimeCallFailedException("the daemon did not take the archive of the image " + key);
        }
    }

    /** Discards every text of the daemon: the default handler of the client logs it. */
    private static final class Answer extends ResultCallback.Adapter<LoadResponseItem> {
        private final ArchivePipe pipe;
        private volatile boolean refused;

        Answer(ArchivePipe pipe) {
            this.pipe = pipe;
        }

        @Override
        public void onNext(LoadResponseItem item) {
            if (item.isErrorIndicated()) {
                refused = true;
            }
        }

        @Override
        public void onError(Throwable error) {
            refused = true;
            onComplete();
        }

        /** An answer before the last byte: the writer must not wait for a reader that is gone. */
        @Override
        public void onComplete() {
            pipe.stopReading();
            super.onComplete();
        }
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
