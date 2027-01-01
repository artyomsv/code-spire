package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.core.command.WaitContainerResultCallback;
import dev.codespire.runtime.LocalImages;
import dev.codespire.runtime.RuntimeCallFailedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An image that is written into the daemon and run there by its id, with no registry. */
class DockerLocalImagesIT {
    private static final String SOURCE = "alpine:3.20";
    private static final String TAG = "TEST";
    private static final Duration LIMIT = Duration.ofMinutes(2);

    private final DockerRunRuntime runtime = new DockerRunRuntime();
    private final DockerClient client = runtime.client();
    private final LocalImages images = runtime.localImages().orElseThrow();
    private final String name = "spire-test-local-" + UUID.randomUUID();
    private final String key = name + ":" + TAG;
    private byte[] archive;

    @BeforeEach
    void anArchiveOfAnImageThatIsNotHere() throws IOException {
        runtime.ensureImage(SOURCE);
        client.tagImageCmd(SOURCE, name, TAG).exec();
        try (InputStream saved = client.saveImageCmd(name).withTag(TAG).exec()) {
            archive = saved.readAllBytes();
        }
        remove();
    }

    @AfterEach
    void remove() {
        try {
            client.removeImageCmd(key).exec();
        } catch (NotFoundException alreadyGone) {
            // Only some of the tests load it.
        }
    }

    private static void write(OutputStream out, byte[] bytes) {
        try {
            out.write(bytes);
        } catch (IOException closed) {
            throw new UncheckedIOException(closed);
        }
    }

    @Test
    void aLoadedImageIsFoundByItsNameAndRunsByItsId() {
        assertEquals(Optional.empty(), images.find(key));

        String id = images.load(key, out -> write(out, archive), LIMIT);

        assertTrue(id.matches("sha256:[0-9a-f]{64}"), id);
        assertEquals(Optional.of(id), images.find(key));
        assertEquals(DockerCheckImages.Answer.HERE,
                new DockerCheckImages(client, null, null).fetch(id, System.nanoTime()));
        String container = client.createContainerCmd(id).withCmd("true").exec().getId();
        try {
            client.startContainerCmd(container).exec();
            assertEquals(0, client.waitContainerCmd(container).exec(new WaitContainerResultCallback()).awaitStatusCode(1, TimeUnit.MINUTES));
        } finally {
            client.removeContainerCmd(container).withForce(true).exec();
        }
    }

    /** The store, or the registry that the layers come from, can fail in the middle. */
    @Test
    void anArchiveThatBreaksOffIsNotLoadedAndItsOwnFaultComesBack() {
        IllegalStateException broke = new IllegalStateException("TEST-broke");

        IllegalStateException thrown = assertThrows(IllegalStateException.class, () -> images.load(key, out -> {
            write(out, Arrays.copyOf(archive, archive.length / 2));
            throw broke;
        }, LIMIT));

        assertSame(broke, thrown);
        assertEquals(Optional.empty(), images.find(key));
    }

    /** The name in the archive is not the one that was asked for, so nobody could find the image again. */
    @Test
    void anArchiveWithAnotherNameIsAFault() {
        String other = name + ":TEST-other";

        RuntimeCallFailedException thrown =
                assertThrows(RuntimeCallFailedException.class, () -> images.load(other, out -> write(out, archive), LIMIT));

        assertTrue(thrown.getMessage().contains(other), thrown.getMessage());
    }

    @Test
    void aKeyThatNamesARegistryOrHasNoTagIsRefused() {
        for (String refused : new String[] {"registry.example.invalid/check:TEST", "check", "team/check:TEST", "127.0.0.1:5000/check"}) {
            assertThrows(IllegalArgumentException.class, () -> images.find(refused), refused);
        }
    }

    @Test
    void thePlatformIsTheOneOfTheDaemon() {
        assertEquals("linux", images.os());
        assertFalse(images.arch().isBlank());
    }
}
