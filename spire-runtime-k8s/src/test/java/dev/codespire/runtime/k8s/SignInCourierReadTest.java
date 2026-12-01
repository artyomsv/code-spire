package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import dev.codespire.runtime.SignInRuntime;
import dev.codespire.secrets.SealedEnvelope;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.ConfigBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Mole review of be393ab9: once the command has ended, a transient read failure must not lose the sealed result. The
 * arm runs on a client that does not retry by itself, so the arm's own retry is what the test reads.
 */
@EnableKubernetesMockClient(crud = true)
class SignInCourierReadTest {

    KubernetesClient client;

    KubernetesMockServer server;

    private KubernetesClient noRetries;

    @AfterEach
    void close() {
        if (noRetries != null) {
            noRetries.close();
        }
    }

    @Test
    void aPodReadAndALogReadThatFailOnceStillReturnTheResult() throws Exception {
        String unitId = "TEST-signin-transient-read";
        noRetries = new KubernetesClientBuilder()
                .withConfig(new ConfigBuilder(client.getConfiguration()).withRequestRetryBackoffLimit(0).build())
                .build();
        SignInMocks mocks = new SignInMocks(client);
        KubernetesSignInRuntime runtime = new KubernetesSignInRuntime(noRetries, MockUnits.shortConfig());
        SignInMocks.allowLogs(server, unitId);
        CompletableFuture<SignInRuntime.Handle> starting = mocks.startInBackground(runtime, unitId);
        mocks.markRunning(unitId);
        SignInRuntime.Handle started = starting.get(30, TimeUnit.SECONDS);
        byte[] plain = "TEST-credential".getBytes(StandardCharsets.UTF_8);
        String line = SealedEnvelope.seal(plain, SealedEnvelope.decodePublicKey(mocks.publicKeyOf(unitId)));
        mocks.markEnded(unitId, 0, 0);

        server.expect().get().withPath(SignInMocks.podPath(unitId)).andReturn(503, unavailable()).once();
        server.expect().get().withPath(SignInMocks.courierLogPath(unitId)).andReturn(500, unavailable()).once();
        server.expect().get().withPath(SignInMocks.courierLogPath(unitId)).andReturn(200, line + "\n").always();

        assertArrayEquals(plain, runtime.result(started, SignInMocks.RESULT_PATH).orElseThrow());
    }

    private static Status unavailable() {
        return new StatusBuilder().withCode(503).withReason("ServiceUnavailable").withMessage("TEST-raw-reply").build();
    }
}
