package dev.codespire.runworker;

import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.k8s.ClusterNotFitException;
import dev.codespire.runtime.k8s.ClusterSelfCheck;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The run worker refuses to start on a cluster that is not fit (M5-FR-38). On the Kubernetes arm it runs the cluster
 * self-check once at startup, after {@link SealCanaryListener} listens (the probes must reach that canary) and before
 * the messaging channels start, so no run is taken on a cluster the check refuses. A refusal stops startup with one
 * sentence naming the reason and what to do; a Docker worker runs nothing here.
 */
@ApplicationScoped
public class KubernetesStartupCheck {

    /** After the canary listens; before the messaging channels start, at {@code LIBRARY_BEFORE}. */
    static final int PRIORITY = Interceptor.Priority.LIBRARY_BEFORE - 10;

    static final String REASON_FIELD = "selfCheckReason";
    static final String DETAIL_FIELD = "selfCheckDetail";

    private static final Logger LOG = Logger.getLogger(KubernetesStartupCheck.class);

    private static final Map<String, String> WHAT_TO_DO = Map.of(
            ClusterNotFitException.KUBERNETES_TOO_OLD, "this cluster's Kubernetes is older than the run worker"
                    + " supports; upgrade it to 1.29 or later before the run worker can start here",
            ClusterNotFitException.PERMISSION_MISSING, "the run worker's service account lacks a permission the"
                    + " chart's Role grants; install the chart's Role and RoleBinding in the run namespace",
            ClusterNotFitException.PERMISSION_EXCESS, "the run worker's service account holds more than the chart's"
                    + " Role grants; remove the extra binding, since a unit that escapes would inherit it",
            ClusterNotFitException.RUN_NAMESPACE_MISSING, "the run namespace does not exist; create it with the"
                    + " chart, or name the right one in " + KubernetesRuntimeSettings.NAMESPACE_VARIABLE,
            ClusterNotFitException.DEFAULT_DENY_MISSING, "the run namespace has no default-deny NetworkPolicy;"
                    + " install the chart's run namespace policies",
            ClusterNotFitException.EGRESS_NOT_ENFORCED, "this cluster's network plugin does not enforce"
                    + " NetworkPolicy; the run worker will not start here",
            ClusterNotFitException.CANARY_UNREACHABLE, "a probe that its policy lets through could not reach the run"
                    + " worker's canary; check that " + KubernetesSelfCheckSettings.WORKER_LABELS_VARIABLE + " and "
                    + KubernetesRuntimeSettings.POD_IP_VARIABLE + " describe this pod and that its namespace admits"
                    + " the run namespace on the canary port",
            ClusterNotFitException.INGRESS_NOT_ENFORCED, "this cluster's network plugin does not enforce ingress"
                    + " NetworkPolicy; the run worker will not start here",
            ClusterNotFitException.SELF_CHECK_UNFINISHED, "the self-check could not finish; fix the cause the detail"
                    + " names and restart the run worker");

    @ConfigProperty(name = "spire.run.runtime")
    Optional<String> runtimeName;

    @Inject
    KubernetesSelfCheckSettings settings;

    @Inject
    SealCanaryListener canary;

    @Inject
    WorkerRuntimes runtimes;

    @Inject
    BuildLane buildLane;

    @ConfigProperty(name = "spire.run.credential-proxy.mode")
    CredentialProxyMode credentialProxyMode;

    void check(@Observes @Priority(PRIORITY) StartupEvent event) {
        if (WorkerRuntimes.selected(runtimeName.orElse(null)) != RuntimeType.KUBERNETES) {
            return;
        }
        verify(worker -> runtimes.selfCheck().verify(worker));
        if (refusesDrafts()) {
            FieldedLog.warn(LOG, "This worker will refuse every specification and plan run: on Kubernetes their model"
                    + " credential must be in the model proxy. Set the mode to ALL, or switch the build lane off",
                    Map.of("variable", "SPIRE_RUN_CREDENTIAL_PROXY_MODE", "value", credentialProxyMode.name()));
        }
    }

    /** Reviews still run in mode REVIEWS, so this is said and not refused. */
    boolean refusesDrafts() {
        return buildLane.isOn() && !credentialProxyMode.proxiesBuildUnits();
    }

    /** Runs {@code selfCheck} unless the mode is skip; a cluster that is not fit refuses startup. */
    void verify(Consumer<ClusterSelfCheck.Worker> selfCheck) {
        if (settings.mode() == KubernetesSelfCheckSettings.Mode.SKIP) {
            FieldedLog.warn(LOG, "The cluster self-check is skipped: this worker does not prove the cluster enforces"
                    + " NetworkPolicy before it takes runs; the per-unit seal stays the only gate",
                    Map.of("variable", KubernetesSelfCheckSettings.MODE_VARIABLE, "value", "skip"));
            return;
        }
        int port = canary.listeningPort();
        if (port < 0) {
            throw new IllegalStateException("the seal's canary is not listening, so the cluster self-check has"
                    + " nothing to probe; check " + KubernetesSealSettings.CANARY_PORT_VARIABLE
                    + " and restart the run worker.");
        }
        ClusterSelfCheck.Worker worker = settings.worker(port);
        try {
            selfCheck.accept(worker);
        } catch (ClusterNotFitException notFit) {
            throw refusal(notFit);
        }
        FieldedLog.info(LOG, "The cluster self-check passed", Map.of("canary", worker.canary()));
    }

    /** The reason and detail only: the arm's exception never carries fabric8's text, and it has no cause. */
    private static IllegalStateException refusal(ClusterNotFitException notFit) {
        String detail = notFit.detail() == null ? "" : notFit.detail();
        FieldedLog.error(LOG, "The cluster self-check refused this cluster",
                Map.of(REASON_FIELD, notFit.reason(), DETAIL_FIELD, detail));
        String whatToDo = WHAT_TO_DO.getOrDefault(notFit.reason(),
                "the self-check refused this cluster; fix the cause the detail names and restart the run worker");
        return new IllegalStateException("The cluster self-check refused this cluster (" + notFit.reason() + ": "
                + detail + "): " + whatToDo + ".");
    }
}
