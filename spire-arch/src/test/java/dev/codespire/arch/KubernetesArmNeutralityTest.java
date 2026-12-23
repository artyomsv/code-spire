package dev.codespire.arch;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static dev.codespire.arch.CoreIsProviderNeutralTest.HARNESS_NAME;
import static dev.codespire.arch.CoreIsProviderNeutralTest.read;
import static dev.codespire.arch.CoreIsProviderNeutralTest.relative;
import static dev.codespire.arch.CoreIsProviderNeutralTest.repoRoot;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The Kubernetes arm (M5) against the neutrality rules of {@link CoreIsProviderNeutralTest}: the worker's two
 * roots that name the arm, the arm's short package name, and the arm and chart naming no harness or vendor.
 */
class KubernetesArmNeutralityTest {

    /** The worker files that may name the Kubernetes arm, each with its reason; part of the core scan's allowlist. */
    static final Map<String, String> COMPOSITION_ROOTS = compositionRoots();

    /**
     * The names of harnesses and their vendors. Narrower than {@link CoreIsProviderNeutralTest#HARNESS_NAME}: it
     * leaves out "kubernetes" and "docker", because the Kubernetes arm and the chart are about Kubernetes.
     */
    private static final Pattern HARNESS_OR_VENDOR_NAME =
            Pattern.compile("(?i)(codex|opencode|claude[-_]?code|anthropic|openai|chatgpt)");

    private static Map<String, String> compositionRoots() {
        Map<String, String> roots = new LinkedHashMap<>();
        roots.put("spire-run-worker/src/main/java/dev/codespire/runworker/KubernetesRuntimeSettings.java",
                "Composition root beside WorkerRuntimes: builds the Kubernetes arm's config from the worker's "
                        + "settings and its own pod (M5). Read only when that arm is selected.");
        roots.put("spire-run-worker/src/main/java/dev/codespire/runworker/KubernetesSealSettings.java",
                "The Kubernetes arm's seal settings (M5), split out of KubernetesRuntimeSettings and read only "
                        + "through it. It names the arm, its config type and its config keys, nothing else.");
        roots.put("spire-run-worker/src/main/java/dev/codespire/runworker/SealCanaryListener.java",
                "The Kubernetes arm's seal canary (M5): a listener only that arm's unit pods probe, so it opens "
                        + "only when that arm is selected. It names the arm to decide whether to listen, nothing else.");
        roots.put("spire-run-worker/src/main/java/dev/codespire/runworker/KubernetesStoreSettings.java",
                "The Kubernetes arm's way to a build store, split out of KubernetesRuntimeSettings and read only "
                        + "when the kubernetes runtime is selected. It chooses no arm.");
        roots.put("spire-run-worker/src/main/java/dev/codespire/runworker/KubernetesSelfCheckSettings.java",
                "The Kubernetes arm's cluster self-check settings (M5-FR-38): its mode and the worker's pod labels. "
                        + "Read only when that arm is selected; it names the arm and its keys, nothing else.");
        roots.put("spire-run-worker/src/main/java/dev/codespire/runworker/KubernetesStartupCheck.java",
                "Runs the Kubernetes arm's cluster self-check at startup (M5-FR-38), only when that arm is "
                        + "selected. It names the arm to decide whether to check, nothing else.");
        return Map.copyOf(roots);
    }

    /**
     * The Kubernetes arm and the chart place a unit; they must not know what runs in it (M5-FR-40). Unlike
     * the core scan, comments count here: a vendor name in a comment is the first step to one in code.
     */
    @Test
    void theKubernetesArmAndTheChartNameNoHarnessOrVendor() {
        List<String> violations = new ArrayList<>();
        for (Path file : kubernetesArmAndChartFiles()) {
            String[] lines = read(file).split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (HARNESS_OR_VENDOR_NAME.matcher(lines[i]).find()) {
                    violations.add(relative(file) + ":" + (i + 1) + "\n      " + lines[i].strip());
                }
            }
        }
        if (!violations.isEmpty()) {
            fail(violations.size() + " harness or vendor name(s) in spire-runtime-k8s or the chart templates:\n\n  "
                    + String.join("\n  ", violations)
                    + "\n\nState the need as a neutral capability instead (M5-FR-40).\n");
        }
    }

    /** Guards the guard: a wrong root would scan nothing and pass. */
    @Test
    void theKubernetesScanReachesTheModuleAndTheChart() {
        List<Path> files = kubernetesArmAndChartFiles();
        assertTrue(files.stream().anyMatch(p -> relative(p).startsWith("spire-runtime-k8s/")),
                "no spire-runtime-k8s file scanned");
        assertTrue(files.stream().anyMatch(p -> relative(p).startsWith("deploy/helm/spire/templates/")),
                "no chart template scanned");
        assertTrue(HARNESS_OR_VENDOR_NAME.matcher("image: spire-agent-codex").find());
        assertTrue(HARNESS_OR_VENDOR_NAME.matcher("host: api.openai.com").find());
        assertFalse(HARNESS_OR_VENDOR_NAME.matcher("name: spire-model-proxy").find());
    }

    /** The arm's package is runtime.k8s: an import of one of its types names no "kubernetes" at all. */
    @Test
    void theCoreScanCatchesTheArmsShortPackageName() {
        assertTrue(HARNESS_NAME.matcher("import dev.codespire.runtime.k8s.UnitRefused;").find());
        assertFalse(HARNESS_NAME.matcher("String k8sless = \"x\";").find());
    }

    /** The roots exist: an allowlist entry for a file that was moved or renamed exempts nothing and hides that. */
    @Test
    void everyCompositionRootExists() {
        for (String root : COMPOSITION_ROOTS.keySet()) {
            assertTrue(Files.isRegularFile(repoRoot().resolve(root)), root);
        }
    }

    private static List<Path> kubernetesArmAndChartFiles() {
        List<Path> files = new ArrayList<>();
        for (String directory : List.of("spire-runtime-k8s/src", "deploy/helm/spire/templates")) {
            try (Stream<Path> tree = Files.walk(repoRoot().resolve(directory))) {
                tree.filter(Files::isRegularFile).forEach(files::add);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot walk " + directory, e);
            }
        }
        return files;
    }
}
