package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.InspectImageCmd;
import com.github.dockerjava.api.command.PullImageCmd;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AuthConfig;
import com.github.dockerjava.api.model.PullResponseItem;
import dev.codespire.runtime.RegistryCredential;
import dev.codespire.runtime.docker.DockerCheckImages.Answer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** With which login the image of a check is pulled, and what its absence means. Strict fakes of the Docker client. */
class DockerCheckImagesTest {
    private static final String DIGEST = "@sha256:" + "0".repeat(64);
    private static final String SAVED_HOST = "saved.example.invalid";
    private static final String SAVED_IMAGE = SAVED_HOST + "/team/check" + DIGEST;
    private static final String DEPLOYMENT_HOST = "deployment.example.invalid";
    private static final RegistryCredential UNIT = new RegistryCredential(SAVED_HOST, "TEST-unit", "TEST-unit-value");
    private static final RegistryCredential DEPLOYMENT =
            new RegistryCredential(DEPLOYMENT_HOST, "TEST-deployment", "TEST-deployment-value");

    private enum Pull { ARRIVES, IS_REFUSED, LEAVES_NOTHING, NEVER_ENDS, IS_INTERRUPTED }

    private final List<String> pulled = new ArrayList<>();
    private Pull pull = Pull.ARRIVES;
    private boolean isPresent;
    private boolean isDaemonDown;
    private AuthConfig auth;
    private long waitedSeconds;

    private final DockerCheckImages images = new DockerCheckImages(client(), DEPLOYMENT, UNIT);

    private static long deadlineIn(Duration left) {
        return System.nanoTime() + left.toNanos();
    }

    private Answer fetch(String image) {
        return images.fetch(image, deadlineIn(Duration.ofHours(1)));
    }

    @Test
    void theDockerArmPullsWithTheLoginOfThisUnitOnly() {
        assertEquals(Answer.HERE, fetch(SAVED_IMAGE));
        assertEquals("TEST-unit", auth.getUsername());
        assertEquals("TEST-unit-value", auth.getPassword());
        assertEquals(SAVED_HOST, auth.getRegistryAddress());

        auth = null;
        isPresent = false;
        new DockerCheckImages(client(), DEPLOYMENT, null).fetch(SAVED_IMAGE, deadlineIn(Duration.ofHours(1)));
        assertEquals(List.of(SAVED_IMAGE, SAVED_IMAGE), pulled);
        assertNull(auth, "a login stayed for a unit that did not bring it");
    }

    /** An agent image of the deployment can be the image of a check beside one from the saved registry. */
    @Test
    void anImageOfAnotherRegistryNeverGetsTheLoginOfTheUnit() {
        fetch(DEPLOYMENT_HOST + "/team/agent" + DIGEST);
        assertEquals("TEST-deployment", auth.getUsername());

        auth = null;
        isPresent = false;
        fetch("public.example.invalid/check" + DIGEST);
        assertNull(auth);
    }

    /** The daemon uses a login for Docker Hub under this old address only. */
    @Test
    void aLoginForDockerHubHasTheAddressThatTheDaemonLooksFor() {
        for (String typed : List.of("docker.io", "index.docker.io", "registry-1.docker.io")) {
            isPresent = false;
            auth = null;
            RegistryCredential hub = new RegistryCredential(typed, "TEST-hub", "TEST-hub-value");
            new DockerCheckImages(client(), null, hub).fetch("docker.io/team/check" + DIGEST, deadlineIn(Duration.ofHours(1)));
            assertEquals("https://index.docker.io/v1/", auth.getRegistryAddress(), typed);
            assertEquals("TEST-hub", auth.getUsername());
        }
    }

    /** An id is in no registry, and the daemon would ask Docker Hub for an image with the name "sha256". */
    @Test
    void anImageThatWasLoadedHereIsNeverPulled() {
        String id = "sha256:" + "a".repeat(64);
        assertEquals(Answer.UNAVAILABLE, fetch(id));
        isPresent = true;
        assertEquals(Answer.HERE, fetch(id));
        assertEquals(List.of(), pulled);
    }

    @Test
    void aRefusedPullAndAPullThatLeavesNothingAreAnImageThatIsNotThere() {
        pull = Pull.IS_REFUSED;
        assertEquals(Answer.UNAVAILABLE, fetch(SAVED_IMAGE));
        pull = Pull.LEAVES_NOTHING;
        assertEquals(Answer.UNAVAILABLE, fetch(SAVED_IMAGE));
    }

    @Test
    void aRegistryThatDoesNotAnswerWithinTheLimitOfAPullIsUnavailable() {
        pull = Pull.NEVER_ENDS;
        assertEquals(Answer.UNAVAILABLE, fetch(SAVED_IMAGE));
        assertEquals(600, waitedSeconds);
    }

    /** The time limit of the verify came first: the image may be there. */
    @Test
    void aPullStopsAtTheTimeLimitOfTheVerify() {
        pull = Pull.NEVER_ENDS;
        assertEquals(Answer.OUT_OF_TIME, images.fetch(SAVED_IMAGE, deadlineIn(Duration.ofSeconds(30))));
        assertTrue(waitedSeconds <= 30, "waited " + waitedSeconds);

        pulled.clear();
        assertEquals(Answer.OUT_OF_TIME, images.fetch(SAVED_IMAGE, System.nanoTime() - 1));
        assertEquals(List.of(), pulled);
    }

    @Test
    void aDaemonThatDoesNotAnswerSaysNothingOfTheImage() {
        isDaemonDown = true;
        assertEquals(Answer.UNKNOWN, fetch(SAVED_IMAGE));
        assertEquals(Answer.UNKNOWN, fetch("sha256:" + "a".repeat(64)));
    }

    @Test
    void aWorkerThatStopsSaysNothingOfTheImage() {
        pull = Pull.IS_INTERRUPTED;
        try {
            assertEquals(Answer.UNKNOWN, fetch(SAVED_IMAGE));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    private DockerClient client() {
        return fake(DockerClient.class, (proxy, method, args) -> switch (method.getName()) {
            case "inspectImageCmd" -> inspection();
            case "pullImageCmd" -> pullOf((String) args[0]);
            default -> throw new AssertionError(method);
        });
    }

    private InspectImageCmd inspection() {
        return fake(InspectImageCmd.class, (proxy, method, args) -> {
            if (!method.getName().equals("exec")) throw new AssertionError(method);
            if (isDaemonDown) throw new IllegalStateException("TEST-daemon");
            if (!isPresent) throw new NotFoundException("TEST-absent");
            return null;
        });
    }

    @SuppressWarnings("unchecked") // PullImageCmd.exec always takes a callback for PullResponseItem.
    private PullImageCmd pullOf(String image) {
        pulled.add(image);
        return fake(PullImageCmd.class, (proxy, method, args) -> switch (method.getName()) {
            case "withAuthConfig" -> {
                auth = (AuthConfig) args[0];
                yield proxy;
            }
            case "exec" -> ending((ResultCallback<PullResponseItem>) args[0]);
            default -> throw new AssertionError(method);
        });
    }

    private ResultCallback.Adapter<PullResponseItem> ending(ResultCallback<PullResponseItem> callback) {
        return new ResultCallback.Adapter<>() {
            @Override
            public boolean awaitCompletion(long timeout, TimeUnit unit) throws InterruptedException {
                waitedSeconds = unit.toSeconds(timeout);
                switch (pull) {
                    case NEVER_ENDS -> { return false; }
                    case IS_INTERRUPTED -> throw new InterruptedException("TEST-interrupt");
                    case IS_REFUSED -> callback.onError(new IllegalStateException("TEST-denied"));
                    case ARRIVES -> isPresent = true;
                    case LEAVES_NOTHING -> isPresent = false;
                }
                return true;
            }
        };
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
