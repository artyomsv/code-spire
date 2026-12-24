package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyUnitSpec;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Units whose reader gets a finished build from a build store, as the run worker builds them. Placeholders only. */
final class StoredUnits {
    static final String TLS_LINK = "https://test-store.example/TEST-builds/TEST-object?X-Amz-Signature=TEST-signature";
    static final String PLAIN_LINK = "http://test-store.example:9000/TEST-builds/TEST-object?X-Amz-Signature=TEST-signature";
    static final String ADDRESS = "10.0.0.5";

    private StoredUnits() {
    }

    static Map<String, String> link(String link, String address) {
        Map<String, String> store = new HashMap<>(Map.of("SPIRE_STORE_GET_URL", link, "SPIRE_STORE_KEY", "TEST-data-key",
                "SPIRE_STORE_RUN", "TEST-run-previous"));
        if (address != null) {
            store.put("SPIRE_STORE_ADDRESS", address);
        }
        return store;
    }

    /** A held build whose clone reads the checkpoint of another build from the store. */
    static RunUnitSpec continued(String runId, Map<String, String> store) {
        RunUnitSpec held = TestUnits.held(runId);
        return held.withInit(new ContainerSpec(held.init().image(), held.init().argv(), store, held.init().mounts()));
    }

    /** What a permit publishes when the build is read from the store: no mount, and the link beside the credential. */
    static RunUnitSpec permitted(String runId) {
        RunUnitSpec disk = TestUnits.permitted(runId);
        Map<String, String> environment = link(TLS_LINK, null);
        environment.putAll(disk.publisher().environment());
        return disk.withPublisher(new ContainerSpec(disk.publisher().image(), disk.publisher().argv(), environment, List.of()));
    }

    static VerifyUnitSpec verify() {
        String volume = VerifyUnitSpec.VOLUME_PREFIX + VerifyMocks.ATTEMPT;
        ContainerSpec prepare = new ContainerSpec(VerifyMocks.PUBLISHER_IMAGE, List.of("spire-verify-prepare"),
                link(TLS_LINK, null), List.of(Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH)));
        return new VerifyUnitSpec(VerifyMocks.RUN, VerifyMocks.ATTEMPT, prepare,
                List.of(VerifyMocks.check(VerifyMocks.AGENT_IMAGE, volume, "TEST-check")), EnterpriseEnvironment.NONE,
                4L << 30, 2_000_000_000L, 2L << 30, Duration.ofSeconds(60));
    }
}
