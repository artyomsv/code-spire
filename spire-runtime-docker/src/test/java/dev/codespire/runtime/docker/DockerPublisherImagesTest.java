package dev.codespire.runtime.docker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.InspectImageCmd;
import com.github.dockerjava.api.command.PullImageCmd;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AuthConfig;
import com.github.dockerjava.api.model.PullResponseItem;
import dev.codespire.runtime.PublisherImages;
import dev.codespire.runtime.PublisherImages.Fetch;
import dev.codespire.runtime.PublisherImages.Presence;
import dev.codespire.runtime.RegistryCredential;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Strict Docker client. Even asking for a container command fails the test. */
class DockerPublisherImagesTest {
    private static final String HOST = "registry.example.invalid";
    private static final String REPO = HOST + "/team/publisher";
    private static final String IMAGE = REPO + ":TEST-1";
    private static final String SECRET = "TEST-registry-secret";

    private enum Completion { SUCCESS, DENIED, STREAM_ERROR, TIMEOUT, INTERRUPTED, MISSING }

    private final List<String> inspected = new ArrayList<>();
    private final List<String> pulls = new ArrayList<>();
    private Completion completion = Completion.SUCCESS;
    private PullResponseItem response;
    private boolean present;
    private boolean daemonDown;
    private AuthConfig auth;
    private String tag;
    private long timeoutSeconds;

    private final PublisherImages runtime = new DockerRunRuntime(client(),
            new RegistryCredential(HOST, "TEST-user", SECRET),
            new DockerRunRuntime.Settings(DockerRunRuntime.DEFAULT_EGRESS_IMAGE, TaskLimits.STANDARD));

    @Test
    void presentImageNeedsOnlyLocalInspectionEvenIfItArrivedBeforeFetch() {
        present = true;
        assertEquals(Presence.PRESENT, runtime.inspectPublisherImage(IMAGE));
        assertEquals(List.of(IMAGE), inspected);
        assertEquals(Fetch.READY, runtime.fetchPublisherImage(IMAGE));
        assertEquals(List.of(IMAGE, IMAGE), inspected);
        assertTrue(pulls.isEmpty());
    }

    @Test
    void onlyNotFoundMeansAbsentAndNeitherInspectionPulls() {
        assertEquals(Presence.ABSENT, runtime.inspectPublisherImage(IMAGE));
        daemonDown = true;
        assertEquals(Presence.INSPECTION_FAILED, runtime.inspectPublisherImage(IMAGE));
        assertEquals(Fetch.INSPECTION_FAILED, runtime.fetchPublisherImage(IMAGE));
        assertTrue(pulls.isEmpty());
    }

    @Test
    void privatePullUsesMatchingAuthAndRechecksTheExactTag() {
        assertEquals(Fetch.READY, runtime.fetchPublisherImage(IMAGE));
        assertEquals(List.of(REPO), pulls);
        assertEquals("TEST-1", tag);
        assertEquals(HOST, auth.getRegistryAddress());
        assertEquals("TEST-user", auth.getUsername());
        assertEquals(SECRET, auth.getPassword());
        assertEquals(600, timeoutSeconds);
        assertEquals(List.of(IMAGE, IMAGE), inspected);
    }

    @Test
    void anotherRegistryGetsTheWholeDigestAndNoPrivateCredential() {
        String digest = "other.example.invalid/team/publisher@sha256:" + "0".repeat(64);
        assertEquals(Fetch.READY, runtime.fetchPublisherImage(digest));
        assertEquals(List.of(digest), pulls);
        assertEquals(List.of(digest, digest), inspected);
        assertNull(auth);
        assertNull(tag);
    }

    @Test
    void completionWithoutTheRequestedImageIsNotSuccess() {
        completion = Completion.MISSING;
        assertEquals(Fetch.STILL_MISSING, runtime.fetchPublisherImage(REPO));
        assertEquals("latest", tag);
        assertEquals(List.of(REPO, REPO), inspected);
    }

    @Test
    void registryDenialDiscardsTheRawError() {
        completion = Completion.DENIED;
        Logger root = Logger.getLogger("");
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        StreamHandler listener = new StreamHandler(log, new SimpleFormatter());
        root.addHandler(listener);
        try {
            assertEquals(Fetch.PULL_FAILED, runtime.fetchPublisherImage(IMAGE));
        } finally {
            root.removeHandler(listener);
            listener.close();
        }
        assertFalse(log.toString().contains("TEST-denied"));
        assertFalse(log.toString().contains(SECRET));
        assertFalse(log.toString().contains("TEST-user"));
        assertEquals(List.of(IMAGE), inspected);
    }

    @Test
    void errorInTheResponseStreamSurvivesNormalCompletionAsASafeFailure() throws Exception {
        completion = Completion.STREAM_ERROR;
        response = new ObjectMapper().readValue("""
                {"errorDetail":{"message":"TEST-denied"},"error":"TEST-denied"}
                """, PullResponseItem.class);
        assertEquals(Fetch.PULL_FAILED, runtime.fetchPublisherImage(IMAGE));
    }

    @Test
    void timeoutIsDistinctAndBounded() {
        completion = Completion.TIMEOUT;
        assertEquals(Fetch.TIMED_OUT, runtime.fetchPublisherImage(IMAGE));
        assertEquals(600, timeoutSeconds);
        assertEquals(List.of(IMAGE), inspected);
    }

    @Test
    void interruptionRestoresTheThreadFlag() {
        completion = Completion.INTERRUPTED;
        try {
            assertEquals(Fetch.INTERRUPTED, runtime.fetchPublisherImage(IMAGE));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private DockerClient client() {
        return fake(DockerClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "inspectImageCmd" -> inspect((String) args[0]);
            case "pullImageCmd" -> pull((String) args[0]);
            default -> throw new AssertionError(method);
        });
    }

    private InspectImageCmd inspect(String image) {
        return fake(InspectImageCmd.class, (proxy, method, args) -> {
            if (!method.getName().equals("exec")) throw new AssertionError(method);
            inspected.add(image);
            if (daemonDown) throw new IllegalStateException("TEST-daemon " + SECRET);
            if (!present) throw new NotFoundException("TEST-absent");
            return null;
        });
    }

    @SuppressWarnings("unchecked") // PullImageCmd.exec always takes a callback for PullResponseItem.
    private PullImageCmd pull(String image) {
        pulls.add(image);
        return fake(PullImageCmd.class, (proxy, method, args) -> {
            switch (method.getName()) {
                case "withAuthConfig" -> auth = (AuthConfig) args[0];
                case "withTag" -> tag = (String) args[0];
                case "exec" -> { return completion((ResultCallback<PullResponseItem>) args[0]); }
                default -> throw new AssertionError(method);
            }
            return proxy;
        });
    }

    private ResultCallback.Adapter<PullResponseItem> completion(ResultCallback<PullResponseItem> callback) {
        return new ResultCallback.Adapter<>() {
            @Override
            public boolean awaitCompletion(long timeout, TimeUnit unit) throws InterruptedException {
                timeoutSeconds = unit.toSeconds(timeout);
                switch (completion) {
                    case INTERRUPTED -> throw new InterruptedException("TEST-interrupt");
                    case TIMEOUT -> { return false; }
                    case DENIED -> callback.onError(new IllegalStateException("TEST-denied " + SECRET));
                    case STREAM_ERROR -> {
                        callback.onNext(response);
                        callback.onComplete();
                    }
                    case SUCCESS, MISSING -> {
                        present = completion == Completion.SUCCESS;
                        callback.onComplete();
                    }
                }
                return true;
            }
        };
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
