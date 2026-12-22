package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.ListContainersCmd;
import com.github.dockerjava.api.command.LogContainerCmd;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import dev.codespire.runtime.EgressAttempt;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What is kept of a unit's proxy logs when one of them cannot be read. A real daemon does not fail a log read on
 * demand, so the client is a stand-in whose containers are named after their role; the real lines are
 * {@link DockerModelProxyIT}'s.
 */
class ProxyRecordsTest {

    private static final String RUN_ID = "TEST-run";

    private static final EgressAttempt MODEL_HOST = new EgressAttempt("model.example.test", 443, true);

    private static final EgressAttempt WEB_HOST =
            new EgressAttempt("site.example.test", 443, true).from(EgressAttempt.Source.WEB);

    /** What each proxy logged, by role. A role that is absent has a container whose log cannot be read. */
    private static ProxyRecords reading(Map<String, String> hostByRole) {
        DockerClient client = fake(DockerClient.class, (self, method, args) -> switch (method.getName()) {
            case "listContainersCmd" -> listing();
            case "logContainerCmd" -> logging(hostByRole.get((String) args[0]));
            default -> throw new UnsupportedOperationException(method.getName());
        });
        return new ProxyRecords(client, new EgressProxyContainer(client, "TEST-egress"), new ModelProxyContainer(client));
    }

    /** One container for whatever role is asked for, its id the role. */
    private static ListContainersCmd listing() {
        AtomicReference<String> role = new AtomicReference<>();
        return fake(ListContainersCmd.class, (self, method, args) -> {
            if (method.getName().equals("exec")) {
                return List.of(containerCalled(role.get()));
            }
            if (args[0] instanceof Map<?, ?> labels) {
                role.set((String) labels.get(DockerRunRuntime.ROLE_LABEL));
            }
            return self;
        });
    }

    private static Container containerCalled(String id) {
        return new Container() {
            @Override
            public String getId() {
                return id;
            }
        };
    }

    /** A log with one request that reached {@code host}, or for null one the daemon refuses to give. */
    private static LogContainerCmd logging(String host) {
        return fake(LogContainerCmd.class, (self, method, args) -> {
            if (!method.getName().equals("exec")) {
                return self;
            }
            if (host == null) {
                throw new IllegalStateException("TEST the daemon cannot read this log");
            }
            @SuppressWarnings("unchecked")
            ResultCallback<Frame> callback = (ResultCallback<Frame>) args[0];
            String lines = "Request (file descriptor 7): CONNECT " + host + ":443 HTTP/1.1\n"
                    + "Established connection to host \"" + host + "\" using file descriptor 8.\n";
            callback.onNext(new Frame(StreamType.STDOUT, lines.getBytes(StandardCharsets.UTF_8)));
            callback.onComplete();
            return callback;
        });
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    @Test
    void bothProxiesAreRecordedWhenBothCanBeRead() {
        ProxyRecords records = reading(Map.of(DockerRunNetworks.PROXY, MODEL_HOST.host(),
                DockerRunNetworks.WEB, WEB_HOST.host()));

        assertEquals(List.of(MODEL_HOST, WEB_HOST), records.egressOf(RUN_ID));
    }

    /** The model's record explains a failed run, so a web log that is lost must not take it along. */
    @Test
    void anUnreadableWebLogKeepsTheModelsRecord() {
        ProxyRecords records = reading(Map.of(DockerRunNetworks.PROXY, MODEL_HOST.host()));

        assertEquals(List.of(MODEL_HOST), records.egressOf(RUN_ID));
    }
}
