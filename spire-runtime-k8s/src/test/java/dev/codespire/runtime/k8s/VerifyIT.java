package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.CheckInternet;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A verify of a parked build on a real cluster: what only a kubelet, a storage class and a network plugin can show. Two
 * pods use one claim in turn; the checks run where the prepare pod left the tree, see nothing of the build and reach
 * nothing; the time limit ends a check and keeps its output. Run with the chart's own Role, so a verb it lacks fails
 * here. The prepare program is the test image's stand-in, which fails unless its pod is what a prepare pod must be.
 */
@Tag("kind")
class VerifyIT {
    private static final PublicationKey BINDING = new PublicationKey("c".repeat(64));
    /** Git works on the tree only when the claim's root is named safe: its owner is not the check's user. */
    private static final String GIT = "git status --short && git log -1 --format=%s";
    private static final String WHAT_IT_SEES = "cat work; pwd; "
            + "[ -e /var/run/secrets/kubernetes.io/serviceaccount/token ] || echo TEST-no-token; "
            + "[ -e /handoff ] || echo TEST-no-handoff; env | grep -q TEST_CLONE || echo TEST-no-credential";

    private String namespace;
    private KubernetesClient worker;
    private KubernetesRunRuntime runtime;
    private final List<String> lines = new ArrayList<>();

    @BeforeEach
    void aWorkerWithTheChartsRole() {
        namespace = KindCluster.newNamespace("test-verify");
        worker = ChartRoleIT.impersonatingTheChartRole(namespace);
        runtime = aRuntime();
    }

    @AfterEach
    void removeTheNamespace() {
        worker.close();
        ClusterUnits.deleteNamespace(namespace);
    }

    /** Each call is a runtime with nothing in its memory, as a worker that has just started. */
    private KubernetesRunRuntime aRuntime() {
        return new KubernetesRunRuntime(worker, ClusterUnits.config(namespace),
                new RegistryImageReader(HttpClient.newHttpClient(), null));
    }

    /** A build that reached its checkpoint and was parked: its anchor and its claim, and nothing else. */
    private RunHandle builtAndParked(RunUnitSpec unit) {
        RunHandle handle = runtime.createHeld(unit, BINDING);
        assertTrue(runtime.salvage(handle).salvaged());
        assertEquals(PublishEnd.ended(), runtime.publish(handle, lines::add), lines.toString());
        runtime.park(handle);
        return handle;
    }

    /** One attempt on a parked build: who it is, how long it may take, and the operator's commands. */
    private record Attempt(String runId, UUID id, Duration timeout) {
        VerifyUnitSpec with(String... commands) {
            String volume = VerifyUnitSpec.VOLUME_PREFIX + id;
            ContainerSpec prepare = new ContainerSpec(KindCluster.UNIT_IMAGE, List.of("spire-verify-prepare"),
                    Map.of("TEST_CLONE", "TEST-clone-credential"),
                    List.of(Mount.readOnly(VerifyUnitSpec.HANDOFF, "/handoff"),
                            Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH)));
            List<ContainerSpec> checks = new ArrayList<>();
            for (String command : commands) {
                checks.add(new ContainerSpec(KindCluster.UNIT_IMAGE, List.of(command), Map.of(),
                        List.of(Mount.writable(volume, VerifyUnitSpec.WORKSPACE_PATH)), ClusterUnits.SHELL));
            }
            return new VerifyUnitSpec(runId, id, prepare, checks, EnterpriseEnvironment.NONE, 256L << 20,
                    500_000_000L, 256L << 20, timeout);
        }
    }

    private static Attempt attempt(String runId) {
        return new Attempt(runId, UUID.randomUUID(), Duration.ofMinutes(5));
    }

    private static List<Integer> exits(VerifyRun run) {
        return run.checks().stream().map(VerifyRun.Check::exitCode).toList();
    }

    /** Every object of the run's verify attempts, their Secrets too, read as the cluster's administrator. */
    private List<String> whatAVerifyLeft(String runId) {
        List<String> left = new ArrayList<>();
        for (HasMetadata object : new VerifyObjects(KindCluster.client(), namespace).listed(runId, null)) {
            left.add(object.getKind() + "/" + object.getMetadata().getName());
        }
        for (HasMetadata secret : KindCluster.client().secrets().inNamespace(namespace)
                .withLabel(UnitNames.UNIT_LABEL, UnitNames.digest(runId)).withLabel(VerifyNames.ATTEMPT_LABEL).list()
                .getItems()) {
            left.add("Secret/" + secret.getMetadata().getName());
        }
        return left;
    }

    /** Asks for the site by name, for a second name, and for the site's address without the proxy. */
    private static String asksFor(ClusterSite site) {
        return "exec 2>/dev/null; site=no; for i in $(seq 1 5); do wget -q -T 4 -O - http://" + site.host() + "/ | grep -q "
                + ClusterSite.ANSWER + " && site=yes && break; sleep 1; done; echo TEST-site $site; "
                + "wget -q -T 8 -O /dev/null http://other.example.test/ && echo TEST-other yes || echo TEST-other no; "
                + "nc -w 4 " + site.address() + " 80 </dev/null && echo TEST-direct yes || echo TEST-direct no";
    }

    /** The repository's internet setting names one site: a check opens it through the attempt's web proxy, and no other way. */
    @Test
    void aCheckOpensAListedSiteThroughItsWebProxyAndNothingElse() {
        ClusterSite site = ClusterSite.start();
        try {
            String runId = ClusterUnits.runId();
            RunHandle handle = builtAndParked(ClusterUnits.held(runId, "echo TEST-work > /handoff/work"));
            Attempt attempt = attempt(runId);
            KubernetesRunRuntime opened = new KubernetesRunRuntime(worker, ClusterUnits.config(namespace)
                    .withAgentAllowedCidrs(List.of(site.address() + "/32")), new RegistryImageReader(HttpClient.newHttpClient(), null));
            CheckInternet listed = CheckInternet.through(new EgressPolicy(EgressPolicy.Mode.ENFORCE, Set.of(site.host())));

            VerifyRun run = opened.verifyHeld(handle, BINDING, attempt.with(asksFor(site)).withInternet(listed), () -> true);

            assertEquals(List.of(0), exits(run), run.checks().toString());
            assertEquals(List.of("TEST-site " + (ClusterSite.isMatchedByAddress() ? "yes" : "no"), "TEST-other no",
                    "TEST-direct no"), run.checks().getFirst().tail());
            runtime.removeVerify(handle, attempt.id());
            assertEquals(List.of(), whatAVerifyLeft(runId), "the web proxy, its policy or its configuration stayed");
            runtime.destroyHeld(handle, BINDING);
        } finally {
            site.remove();
        }
    }

    @Test
    void aParkedBuildIsCheckedOnItsPreparedTreeAndCanStillBePublished() {
        String runId = ClusterUnits.runId();
        RunUnitSpec unit = ClusterUnits.held(runId, "echo TEST-work > /handoff/work");
        RunHandle handle = builtAndParked(unit);
        Attempt attempt = attempt(runId);
        String reach = KindCluster.tryOnce(KindCluster.canaryTarget()) + " && echo TEST-reached-the-worker; "
                + KindCluster.tryOnce(ClusterUnits.apiAddress()) + " && echo TEST-reached-the-api; "
                + KindCluster.tryOnce("1.1.1.1:443") + " && echo TEST-reached-a-public-address; echo TEST-probed";

        VerifyRun run = aRuntime().verifyHeld(handle, BINDING, attempt.with(GIT, WHAT_IT_SEES, reach), () -> true);

        assertEquals(VerifyRun.Prepare.PREPARED, run.prepare());
        assertTrue(run.preparedHead().matches("[0-9a-f]{40}"), run.preparedHead());
        assertEquals(List.of(0, 0, 0), exits(run), run.checks().toString());
        assertEquals(List.of("TEST-checkpoint"), run.checks().get(0).tail(), "git refused the tree, or it is not clean");
        assertEquals(List.of("TEST-work", VerifyUnitSpec.WORKSPACE_PATH, "TEST-no-token", "TEST-no-handoff",
                "TEST-no-credential"), run.checks().get(1).tail());
        assertEquals(List.of("TEST-probed"), run.checks().get(2).tail(), "a check reached out of its pod");

        runtime.removeVerify(handle, attempt.id());
        assertEquals(List.of(), whatAVerifyLeft(runId));
        runtime.removeVerify(handle, attempt.id());

        List<String> published = new ArrayList<>();
        Finalization end = aRuntime().publishHeld(handle, BINDING, UUID.randomUUID(), ClusterUnits.permitted(unit),
                published::add, () -> true);
        assertTrue(end.salvaged(), published.toString());
        assertTrue(published.contains("TEST-handoff TEST-work"), "the verify changed what the agent left");
        runtime.destroyHeld(handle, BINDING);
    }

    @Test
    void theFirstFailedCheckStopsTheRestAndItsOutputComesBack() {
        String runId = ClusterUnits.runId();
        RunHandle handle = builtAndParked(ClusterUnits.held(runId, "echo TEST-work > /handoff/work"));
        Attempt attempt = attempt(runId);

        VerifyRun run = runtime.verifyHeld(handle, BINDING,
                attempt.with("echo TEST-passed", "echo TEST-broken >&2; exit 7", "echo TEST-never"), () -> true);

        assertEquals(List.of(0, 7), exits(run), run.checks().toString());
        assertEquals(List.of("TEST-passed"), run.checks().get(0).tail());
        assertEquals(List.of("TEST-broken"), run.checks().get(1).tail());
        assertFalse(run.timedOut());
        runtime.removeVerify(handle, attempt.id());
        assertEquals(List.of(), whatAVerifyLeft(runId));
        runtime.destroyHeld(handle, BINDING);
    }

    /** A deleted pod has no log, so the output is read before the check is stopped. */
    @Test
    void theTimeLimitEndsASleepingCheckAndKeepsWhatItPrinted() {
        String runId = ClusterUnits.runId();
        RunHandle handle = builtAndParked(ClusterUnits.held(runId, "echo TEST-work > /handoff/work"));
        Attempt attempt = new Attempt(runId, UUID.randomUUID(), Duration.ofSeconds(120));

        VerifyRun run = runtime.verifyHeld(handle, BINDING,
                attempt.with("echo TEST-before-the-limit; sleep 3600", "echo TEST-never"), () -> true);

        assertTrue(run.timedOut(), run.toString());
        assertEquals(Collections.singletonList(null), exits(run), "the code of a kill is no result of the check");
        assertEquals(List.of("TEST-before-the-limit"), run.checks().getFirst().tail());
        runtime.removeVerify(handle, attempt.id());
        assertEquals(List.of(), whatAVerifyLeft(runId));
        runtime.destroyHeld(handle, BINDING);
    }

    @Test
    void aBuildThatLeftNoCheckpointRunsNoCheck() {
        String runId = ClusterUnits.runId();
        RunHandle handle = builtAndParked(ClusterUnits.held(runId, "true"));
        Attempt attempt = attempt(runId);

        VerifyRun run = runtime.verifyHeld(handle, BINDING, attempt.with("echo TEST-never"), () -> true);

        assertEquals(VerifyRun.Prepare.CHECKPOINT_MISSING, run.prepare());
        assertEquals(List.of(), run.checks());
        assertNull(KindCluster.client().pods().inNamespace(namespace)
                .withName(VerifyNames.checksPod(runId, attempt.id())).get());
        runtime.removeVerify(handle, attempt.id());
        assertEquals(List.of(), whatAVerifyLeft(runId));
        runtime.destroyHeld(handle, BINDING);
    }
}
