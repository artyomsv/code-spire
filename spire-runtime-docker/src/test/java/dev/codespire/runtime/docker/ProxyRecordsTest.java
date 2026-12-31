package dev.codespire.runtime.docker;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.ListContainersCmd;
import com.github.dockerjava.api.command.LogContainerCmd;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.ModelProxyReport;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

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
        DockerClient client = fake(DockerClient.class, new Daemon(hostByRole));
        return new ProxyRecords(client, new EgressProxyContainer(client, "TEST-egress"), new ModelProxyContainer(client));
    }

    private static <T> T fake(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    /** The two calls that read a proxy's log. */
    private record Daemon(Map<String, String> hostByRole) implements InvocationHandler {

        @Override
        public Object invoke(Object self, Method method, Object[] args) {
            return switch (method.getName()) {
                case "listContainersCmd" -> fake(ListContainersCmd.class, new Listing());
                case "logContainerCmd" -> fake(LogContainerCmd.class, new Log(hostByRole.get((String) args[0])));
                default -> throw new UnsupportedOperationException(method.getName());
            };
        }
    }

    /** One container for whatever role is asked for, its id the role. */
    private static final class Listing implements InvocationHandler {

        private String role;

        @Override
        public Object invoke(Object self, Method method, Object[] args) {
            if (method.getName().equals("exec")) {
                return List.of(new RoleContainer(role));
            }
            if (args[0] instanceof Map<?, ?> labels) {
                role = (String) labels.get(DockerRunRuntime.ROLE_LABEL);
            }
            return self;
        }
    }

    private static final class RoleContainer extends Container {

        private final String role;

        private RoleContainer(String role) {
            this.role = role;
        }

        @Override
        public String getId() {
            return role;
        }
    }

    /** A log with one request that reached {@code host}, or for null one the daemon refuses to give. */
    private record Log(String host) implements InvocationHandler {

        @Override
        @SuppressWarnings("unchecked")
        public Object invoke(Object self, Method method, Object[] args) {
            return method.getName().equals("exec") ? deliveredTo((ResultCallback<Frame>) args[0]) : self;
        }

        private ResultCallback<Frame> deliveredTo(ResultCallback<Frame> reader) {
            if (host == null) {
                throw new IllegalStateException("TEST the daemon cannot read this log");
            }
            String lines = "Request (file descriptor 7): CONNECT " + host + ":443 HTTP/1.1\n"
                    + "Established connection to host \"" + host + "\" using file descriptor 8.\n";
            reader.onNext(new Frame(StreamType.STDOUT, lines.getBytes(StandardCharsets.UTF_8)));
            reader.onComplete();
            return reader;
        }
    }

    @Test
    void aTimedOutModelLogKeepsCountsButCannotConfirmTheLastError() {
        String digest = "a".repeat(64);
        String lines = "spire-model GET /account -> 401\nspire-model POST /model -> 400 error=" + digest + "\n";
        for (boolean complete : List.of(false, true)) {
            DockerClient client = fake(DockerClient.class, (daemon, call, parameters) ->
                    fake(LogContainerCmd.class, (command, method, args) -> {
                        if (!method.getName().equals("exec")) {
                            return command;
                        }
                        @SuppressWarnings("unchecked")
                        ResultCallback<Frame> reader = (ResultCallback<Frame>) args[0];
                        reader.onNext(new Frame(StreamType.STDOUT, lines.getBytes(StandardCharsets.UTF_8)));
                        return new ResultCallback.Adapter<Frame>() {
                            @Override
                            public boolean awaitCompletion(long timeout, TimeUnit unit) {
                                return complete;
                            }
                        };
                    }));

            ModelProxyReport report = new ModelProxyContainer(client).reportOf("TEST-model");
            assertEquals(2, report.requests());
            assertEquals(Map.of("/account", 1), report.unauthorized());
            assertEquals(complete ? digest : "", report.errorDigestOn(Set.of("/model")));
        }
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

    @Test
    void anUnreadableModelLogKeepsTheSitesTheAgentOpened() {
        ProxyRecords records = reading(Map.of(DockerRunNetworks.WEB, WEB_HOST.host()));

        assertEquals(List.of(WEB_HOST), records.egressOf(RUN_ID));
    }
}
