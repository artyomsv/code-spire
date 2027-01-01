package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectImageCmd;
import com.github.dockerjava.api.exception.NotFoundException;
import dev.codespire.runtime.RuntimeCallFailedException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** What the absence of a loaded image means. Strict fakes of the Docker client. */
class DockerLocalImagesTest {
    private static final String KEY = "test-check:test";

    private RuntimeException answer;

    private final DockerLocalImages images = new DockerLocalImages(client());

    @Test
    void anImageThatTheDaemonDoesNotHaveIsAbsent() {
        answer = new NotFoundException("TEST-absent");

        assertEquals(Optional.empty(), images.find(KEY));
    }

    /** Read as "no image", it would be made again, or the check would be reported as one without an image. */
    @Test
    void aFaultOfTheDaemonIsNotAnAbsentImageAndItsWordsStayHere() {
        answer = new IllegalStateException("TEST-words-of-the-daemon");

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class, () -> images.find(KEY));

        assertFalse(failed.getMessage().contains("TEST-words"), failed.getMessage());
        assertNull(failed.getCause());
    }

    private DockerClient client() {
        return fake(DockerClient.class, (proxy, method, args) -> {
            if (!method.getName().equals("inspectImageCmd")) throw new AssertionError(method);
            return inspection();
        });
    }

    private InspectImageCmd inspection() {
        return fake(InspectImageCmd.class, (proxy, method, args) -> {
            if (!method.getName().equals("exec")) throw new AssertionError(method);
            throw answer;
        });
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
