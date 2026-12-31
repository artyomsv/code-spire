package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.WaitContainerCmd;
import com.github.dockerjava.api.exception.DockerClientException;
import com.github.dockerjava.core.command.WaitContainerResultCallback;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.HeldStart;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.StoreLink;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** An end of a publisher that was not read whole is no end: it may have pushed. The wait for a real container is cut here. */
class DockerStoredPublicationEndIT {
    private static final Map<String, String> LINK = Map.of(StoreLink.VARIABLE, "https://store.example.test/TEST-get-link");

    private final StoredUnits units = new StoredUnits();
    private final List<String> lines = new ArrayList<>();
    private RunHandle run;

    @org.junit.jupiter.api.BeforeEach
    void localPublisherImage() {
        units.runtime.ensureImage(StoredUnits.ALPINE);
    }

    @AfterEach
    void clear() {
        Thread.interrupted(); // A test here sets it, and the daemon must still answer the clean-up.
        units.clearAll();
    }

    /** What the wait for the publisher does after the container has ended, or instead of waiting. */
    private interface Wait {
        int code(WaitContainerResultCallback real);
    }

    private static final class CutWait extends WaitContainerResultCallback {
        private final Wait wait;

        private CutWait(Wait wait) {
            this.wait = wait;
        }

        @Override
        public Integer awaitStatusCode(long timeout, TimeUnit unit) {
            return wait.code(this);
        }
    }

    /** The real daemon, whose answer to a wait goes through {@code wait}. */
    private DockerClient waiting(Wait wait) {
        DockerClient real = units.runtime.client();
        return proxied(DockerClient.class, real, (method, arguments) -> method.getName().equals("waitContainerCmd")
                ? proxied(WaitContainerCmd.class, real.waitContainerCmd((String) arguments[0]), (inner, given) ->
                        inner.getName().equals("exec") ? real.waitContainerCmd((String) arguments[0]).exec(new CutWait(wait)) : null)
                : null);
    }

    private interface Answer {
        Object to(Method method, Object[] arguments);
    }

    private static <T> T proxied(Class<T> type, T real, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, arguments) -> {
            Object own = answer.to(method, arguments);
            if (own != null) {
                return own;
            }
            try {
                return method.invoke(real, arguments);
            } catch (InvocationTargetException refused) {
                throw refused.getCause();
            }
        }));
    }

    private Finalization publish(String suffix, String script, Wait wait) {
        String id = units.named(suffix);
        run = new RunHandle(id, id);
        ContainerSpec unused = StoredUnits.part("true", List.of());
        RunUnitSpec publication = new RunUnitSpec(id, unused, unused,
                new ContainerSpec(StoredUnits.ALPINE, List.of("sh", "-c", script), LINK, List.of()), EnterpriseEnvironment.NONE,
                EgressPolicy.OFF, 64L << 20, 500_000_000L, 16L << 20, Duration.ofSeconds(30));
        return new DockerStoredPublication(units.runtime, waiting(wait)).publish(
                new DockerStoredPublication.Permit(run, StoredUnits.KEY, UUID.randomUUID()),
                new DockerStoredPublication.Asked(publication, new HeldStart(() -> true, () -> true), lines::add,
                        HeldPublish.StoredImage.LOCAL_ONLY));
    }

    private static int ended(WaitContainerResultCallback real) {
        try {
            assertTrue(real.awaitCompletion(30, TimeUnit.SECONDS));
            return 0;
        } catch (InterruptedException stopped) {
            throw new IllegalStateException(stopped);
        }
    }

    /** It could push after its permit has ended. */
    @Test
    void aPublisherThatWorksTooLongIsStopped() {
        Finalization end = publish("end-window", "sleep 120", real -> {
            throw new DockerClientException("TEST the window ended");
        });

        assertFalse(end.salvaged());
        assertEquals(List.of(), lines);
        assertFalse(units.isRunning(run.runId(), DockerRunRuntime.DELIVERY));
    }

    @Test
    void aLogThatIsGoneIsNoEnd() {
        Finalization end = publish("end-log", "echo TEST-pushed", real -> {
            int code = ended(real);
            String id = units.byRole(run.runId(), DockerRunRuntime.DELIVERY).orElseThrow().getId();
            units.runtime.client().removeContainerCmd(id).withForce(true).exec();
            return code;
        });

        assertFalse(end.salvaged());
        assertTrue(end.detail().contains("its log could not be read"), end.detail());
        assertEquals(List.of(), lines);
    }

    /** The code of the publisher alone does not say whether it pushed. */
    @Test
    void aLogThatAStopCutIsNoEnd() {
        Finalization end = publish("end-cut", "echo TEST-pushed", real -> {
            int code = ended(real);
            Thread.currentThread().interrupt();
            return code;
        });

        assertFalse(end.salvaged());
        assertTrue(end.detail().contains("its log"), end.detail());
        assertEquals(List.of(), lines);
    }
}
