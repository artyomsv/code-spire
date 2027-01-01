package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.VerifyRun;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs the checks pod of a verify attempt, after {@link VerifyUnits} removed the prepare pod and its credential. Its web
 * proxy comes first when the checks may open hosts; then its policy, the login for its images when they need one, and
 * the pod.
 *
 * <p>Nothing here removes the attempt. The caller does, for every end, and the login goes with it.
 */
final class VerifyChecks {
    static final VerifyRun.Check NEVER_RAN = new VerifyRun.Check(null, 0, List.of());
    private static final Logger LOG = LoggerFactory.getLogger(VerifyChecks.class);

    private final KubernetesClient client;
    private final VerifyPods pods;
    private final VerifyWait waits;
    private final VerifyWeb webs;

    VerifyChecks(KubernetesClient client, VerifyPods pods, VerifyWait waits) {
        this.client = client;
        this.pods = pods;
        this.waits = waits;
        this.webs = new VerifyWeb(client, waits);
    }

    /**
     * With the attempt's web proxy first, for checks that may open hosts: a check's first download must find it.
     *
     * @param pull used only when the unit has a login of its own
     * @throws RuntimeCallFailedException when the quota is full, so that the gate can say so
     */
    VerifyReport.Checks run(VerifyUnit unit, AttemptPull pull, VerifyWait.Bounds bounds) {
        String webIp = null;
        if (unit.spec().internet().throughAProxy()) {
            VerifyWeb.Started web = webs.start(unit, bounds);
            if (web.ip() == null) {
                return withoutAWeb(web.end());
            }
            webIp = web.ip();
        }
        Pod checksPod = pods.checks(unit, bounds.secondsLeft());
        if (!create(unit, pull, webIp == null ? checksPod : VerifyPods.withWeb(checksPod, webIp))) {
            return new VerifyReport.Checks(List.of(NEVER_RAN), false);
        }
        int count = unit.spec().checks().size();
        VerifyWait.Awaited awaited =
                waits.await(new VerifyWait.Target(unit.checksPod(), VerifyNames.check(0), count), bounds);
        // Read before the pod is stopped: a deleted pod has no log.
        VerifyReport.Checks read = new VerifyReport(client, unit.namespace()).checks(awaited, count);
        if (awaited.end() != VerifyWait.End.ENDED) {
            LOG.warn("the checks of run {} did not end by themselves: {} {}", unit.runId(), awaited.end(),
                    awaited.detail());
            stop(unit);
        }
        return read;
    }

    /** No check ran: after a stop none is reported, and a time limit that passed is a timeout. */
    private static VerifyReport.Checks withoutAWeb(VerifyWait.End end) {
        if (end == VerifyWait.End.STOPPED) {
            return new VerifyReport.Checks(List.of(), false);
        }
        return new VerifyReport.Checks(List.of(NEVER_RAN), end == VerifyWait.End.TIMED_OUT);
    }

    private boolean create(VerifyUnit unit, AttemptPull pull, Pod checks) {
        String namespace = unit.namespace();
        boolean hasLogin = unit.spec().pull() != null;
        try {
            client.network().v1().networkPolicies().inNamespace(namespace)
                    .resource(VerifyPolicies.checks(unit)).create();
            if (hasLogin) {
                client.secrets().inNamespace(namespace).resource(PullSecret.of(unit, pull.claim())).create();
            }
            client.pods().inNamespace(namespace)
                    .resource(hasLogin ? VerifyPods.withPullSecretsOf(pull, checks) : checks).create();
            return true;
        } catch (KubernetesClientException notMade) {
            if (ApiServerFault.isQuota(notMade)) {
                throw ApiServerFault.failed("the checks pod of run " + unit.runId() + " could not be created", notMade);
            }
            LOG.warn("the checks pod of run {} could not be created: {}", unit.runId(),
                    ApiServerFault.describe(notMade));
            return false;
        }
    }

    /** Best effort: the caller removes the whole attempt next, and that removal is the one that must succeed. */
    private void stop(VerifyUnit unit) {
        try {
            client.pods().inNamespace(unit.namespace()).withName(unit.checksPod())
                    .withGracePeriod(UnitTeardown.STOP_GRACE.toSeconds()).delete();
        } catch (KubernetesClientException kept) {
            LOG.warn("the pod {} could not be stopped: {}", unit.checksPod(), ApiServerFault.describe(kept));
        }
    }
}
