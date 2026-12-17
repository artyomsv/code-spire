package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.authorization.v1.SelfSubjectAccessReview;
import io.fabric8.kubernetes.api.model.authorization.v1.SelfSubjectAccessReviewBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.VersionInfo;
import java.util.List;

/**
 * The cluster self-check's first three steps: the server is recent enough, the worker holds exactly the chart Role's
 * verbs in the run namespace (none of the ones it must never have), and the namespace has its default-deny policy.
 * Every request is the server version, a SelfSubjectAccessReview or a read in the run namespace: a worker bound to a
 * namespaced Role may make each of them, so this check needs no verb the chart does not grant.
 */
final class SelfCheckAccess {

    /** Native sidecars (the publisher's restart policy) are on by default from 1.29. */
    static final int MIN_MAJOR = 1;
    static final int MIN_MINOR = 29;

    static final String DEFAULT_DENY = "default-deny";

    /** One verb on one resource, optionally a subresource, as RBAC names it. */
    record Permission(String verb, String group, String resource, String subresource) {

        static Permission core(String verb, String resource) {
            return new Permission(verb, "", resource, "");
        }

        String describe() {
            return verb + " " + resource + (subresource.isEmpty() ? "" : "/" + subresource);
        }
    }

    /** The chart Role's rules (deploy/helm/spire/templates/run-worker-rbac.yaml), one verb at a time. */
    static final List<Permission> REQUIRED = List.of(
            Permission.core("create", "configmaps"), Permission.core("delete", "configmaps"),
            Permission.core("get", "configmaps"), Permission.core("list", "configmaps"),
            Permission.core("patch", "configmaps"),
            new Permission("update", "", "configmaps", "finalizers"),
            Permission.core("create", "persistentvolumeclaims"), Permission.core("delete", "persistentvolumeclaims"),
            Permission.core("list", "persistentvolumeclaims"),
            Permission.core("create", "pods"), Permission.core("delete", "pods"), Permission.core("get", "pods"),
            Permission.core("list", "pods"), Permission.core("watch", "pods"),
            new Permission("get", "", "pods", "log"),
            Permission.core("create", "secrets"), Permission.core("delete", "secrets"),
            new Permission("create", "networking.k8s.io", "networkpolicies", ""),
            new Permission("delete", "networking.k8s.io", "networkpolicies", ""),
            new Permission("list", "networking.k8s.io", "networkpolicies", ""));

    /**
     * Verbs the chart Role never grants. A worker that may read, list or watch Secrets reads every unit's credentials;
     * one that may exec, attach, port-forward or add an ephemeral container enters every agent or reaches its ports;
     * one that may patch a NetworkPolicy may open a unit's network after its seal passed.
     */
    static final List<Permission> FORBIDDEN = List.of(
            Permission.core("get", "secrets"),
            Permission.core("list", "secrets"),
            Permission.core("watch", "secrets"),
            new Permission("create", "", "pods", "exec"),
            new Permission("create", "", "pods", "attach"),
            new Permission("create", "", "pods", "portforward"),
            new Permission("patch", "", "pods", "ephemeralcontainers"),
            new Permission("patch", "networking.k8s.io", "networkpolicies", ""));

    private final KubernetesClient client;

    private final String namespace;

    SelfCheckAccess(KubernetesClient client, String namespace) {
        this.client = client;
        this.namespace = namespace;
    }

    /** Returns, or throws {@link ClusterNotFitException} naming the first step that failed. */
    void verify() {
        requireRecentServer();
        requirePermissions();
        requireDefaultDeny();
    }

    private void requireRecentServer() {
        VersionInfo version;
        try {
            version = client.getKubernetesVersion();
        } catch (KubernetesClientException refused) {
            throw ClusterNotFitException.unfinished("could not read the server version", refused);
        }
        int major = leadingNumber(version.getMajor());
        int minor = leadingNumber(version.getMinor());
        if (major < MIN_MAJOR || (major == MIN_MAJOR && minor < MIN_MINOR)) {
            throw new ClusterNotFitException(ClusterNotFitException.KUBERNETES_TOO_OLD, "the server is "
                    + version.getMajor() + "." + version.getMinor() + "; the run worker needs " + MIN_MAJOR + "."
                    + MIN_MINOR + " or later");
        }
    }

    /** "28+" on some managed clusters; a version with no number reads as 0, so it is too old, never assumed new. */
    static int leadingNumber(String text) {
        if (text == null) {
            return 0;
        }
        int end = 0;
        while (end < text.length() && end < 6 && Character.isDigit(text.charAt(end))) {
            end++;
        }
        return end == 0 ? 0 : Integer.parseInt(text.substring(0, end));
    }

    private void requirePermissions() {
        for (Permission permission : REQUIRED) {
            if (!isAllowed(permission)) {
                throw new ClusterNotFitException(ClusterNotFitException.PERMISSION_MISSING, permission.describe()
                        + " in namespace " + namespace + " is not allowed; bind the chart's run worker Role");
            }
        }
        for (Permission permission : FORBIDDEN) {
            if (isAllowed(permission)) {
                throw new ClusterNotFitException(ClusterNotFitException.PERMISSION_EXCESS, permission.describe()
                        + " in namespace " + namespace + " is allowed; the run worker must hold only the chart's Role");
            }
        }
    }

    private boolean isAllowed(Permission permission) {
        SelfSubjectAccessReview review = new SelfSubjectAccessReviewBuilder()
                .withNewSpec().withNewResourceAttributes()
                .withNamespace(namespace)
                .withVerb(permission.verb())
                .withGroup(permission.group())
                .withResource(permission.resource())
                .withSubresource(permission.subresource())
                .endResourceAttributes().endSpec()
                .build();
        SelfSubjectAccessReview answer;
        try {
            answer = client.authorization().v1().selfSubjectAccessReview().create(review);
        } catch (KubernetesClientException refused) {
            throw ClusterNotFitException.unfinished("could not review " + permission.describe(), refused);
        }
        return answer != null && answer.getStatus() != null && Boolean.TRUE.equals(answer.getStatus().getAllowed());
    }

    private void requireDefaultDeny() {
        List<NetworkPolicy> policies;
        try {
            policies = client.network().v1().networkPolicies().inNamespace(namespace).list().getItems();
        } catch (KubernetesClientException refused) {
            throw ClusterNotFitException.unfinished("could not list the policies of namespace " + namespace, refused);
        }
        for (NetworkPolicy policy : policies) {
            if (DEFAULT_DENY.equals(policy.getMetadata().getName())) {
                return;
            }
        }
        throw new ClusterNotFitException(ClusterNotFitException.DEFAULT_DENY_MISSING, "namespace " + namespace
                + " has no NetworkPolicy " + DEFAULT_DENY + "; install the chart's run namespace");
    }
}
