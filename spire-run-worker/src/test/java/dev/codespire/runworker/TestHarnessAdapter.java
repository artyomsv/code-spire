package dev.codespire.runworker;

import dev.codespire.harness.CredentialRoute;
import dev.codespire.harness.HarnessInvocation;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A harness nobody has heard of: its own command, its own vendor host and its own model call path, declared through the
 * harness interface only. It runs as a shell script in the test unit image, and follows the agent image contract: the
 * answer is {@code /handoff/artifact.md} and the end is {@code /handoff/DONE}.
 */
final class TestHarnessAdapter extends RunLauncherTest.FakeAdapter {

    static final String VENDOR_HOST = "api.test-vendor.example";

    /** The path the model proxy stand-in logs a 401 on ({@code spire-test-model-stub:TEST}). */
    static final String MODEL_CALL = "/TEST/model";

    private final String script;

    private final String modelCall;

    private TestHarnessAdapter(String script, String modelCall) {
        this.script = script;
        this.modelCall = modelCall;
    }

    static TestHarnessAdapter answering(String text) {
        return new TestHarnessAdapter("printf '%s' '" + text + "' > /handoff/artifact.md; : > /handoff/DONE", MODEL_CALL);
    }

    /** A harness that runs this shell script in the workspace's image and hands over what it wrote. */
    static TestHarnessAdapter running(String script) {
        return new TestHarnessAdapter(script, MODEL_CALL);
    }

    static TestHarnessAdapter failing() {
        return new TestHarnessAdapter(": > /handoff/DONE; exit 1", MODEL_CALL);
    }

    /** The same harness, whose model call is another path. */
    TestHarnessAdapter declaring(String otherModelCall) {
        return new TestHarnessAdapter(script, otherModelCall);
    }

    @Override
    public List<String> command(HarnessInvocation invocation) {
        return List.of("/bin/sh", "-c", script);
    }

    @Override
    public Set<String> egressHosts(HarnessInvocation invocation) {
        return Set.of(VENDOR_HOST);
    }

    @Override
    public Optional<CredentialRoute> credentialRoute(HarnessInvocation invocation) {
        return Optional.of(new CredentialRoute("https://" + VENDOR_HOST, CredentialRoute.Injection.BEARER,
                Set.of(modelCall), List.of(), Set.of(modelCall)));
    }
}
