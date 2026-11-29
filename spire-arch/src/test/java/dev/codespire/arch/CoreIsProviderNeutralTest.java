package dev.codespire.arch;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The core must not know which integration it is talking to — the SCM it reviews on, the context
 * sources it pulls from, or the harness arm and runtime a factory run executes on.
 *
 * <p>Adapters are swappable only while the shared code makes no provider-dependent
 * decision. Once a saga, worker or read model branches on "is this GitLab?", every
 * later change to that file risks silently breaking the other two providers — and the
 * bug shows up in production, on one platform, not in a test. This check turns that
 * from something a reviewer has to notice into something the build refuses.
 *
 * <p>It has a known limit: it matches provider NAMES, and a provider assumption can be stated without
 * naming one ("ids are monotonic" is true of a comment id and false of a discussion id). Those are
 * found by reviewing semantics, not by this check — see ADR-020.
 *
 * <p>The rule is about decisions, not vocabulary:
 * <ul>
 *   <li><b>Rejected</b> — branching on a provider, or shared code having to choose
 *       between provider-shaped alternatives.</li>
 *   <li><b>Allowed</b> — one rule stated in domain terms that every adapter satisfies.
 *       "Ownership is keyed by the thread a reply arrives under" holds for a comment id
 *       on GitHub and a discussion id on GitLab; the core never learns the difference.</li>
 *   <li><b>Allowed</b> — the composition roots, whose entire job is picking an adapter,
 *       and the enum that declares the names. Those are the {@link #ALLOWED} entries.</li>
 * </ul>
 */
class CoreIsProviderNeutralTest {

    /**
     * The modules that must stay neutral: the domain contract and the three services.
     *
     * <p>The gateway counts. Its per-provider ingress classes live in the adapters, so what
     * remains here is the shared resolve-verify-translate-scope-publish edge every provider
     * flows through — exactly the code where a provider assumption is most costly.
     */
    private static final List<String> CORE_MODULES = List.of("spire-contract", "spire-orchestrator",
            "spire-review-worker", "spire-gateway", "spire-run-worker");

    /**
     * Both plugin axes: the SCM the review runs on, and the context sources it pulls from. They pose
     * the same risk — core code that knows one integration's format or capability — so they get the
     * same rule.
     *
     * <p>No word boundaries: the leak may be a type ({@code BitbucketApiException}), a method
     * ({@code githubConfig}) or a string ({@code "gitlab"}), and an anchored pattern would miss names
     * embedded in a longer identifier.
     */
    private static final Pattern PROVIDER_NAME = Pattern.compile("(?i)(bitbucket|github|gitlab|jira|confluence)");

    /**
     * The factory's axes: the harness arm that runs the agent and the runtime that places it.
     *
     * <p>Not "the same terms" as {@link #PROVIDER_NAME}, and saying so matters: that pattern is
     * deliberately unanchored so it catches {@code githubConfig}, and an unanchored {@code pi} would
     * match {@code spire}, {@code api} and {@code pipeline} — failing the build on this project's own
     * name. The short name therefore matches only in QUALIFIED forms, and those forms are matched
     * case-SENSITIVELY ({@code (?-i:…)}) because under {@code (?i)} the class {@code [A-Z]} also
     * matches lower case and {@code \bPi[A-Z]} is {@code pipeline} again. The reduced sensitivity is
     * a known limit, recorded rather than pretended away. An import-graph scan was rejected: the
     * leak class that motivated a text scan includes string literals, which no import graph sees.
     */
    static final Pattern HARNESS_NAME = Pattern.compile(
            "(?i)(codex|opencode|claude[-_]?code|kubernetes|docker|\\bk8s\\b" // long, or k8s as a word
                    + "|harness\\.pi\\b|HarnessType\\.PI\\b|\"pi\""         // short: qualified forms only
                    + "|(?-i:\\bPi[A-Z]\\w*))");

    /**
     * Files permitted to name a provider, each with the reason it is not a leak. Adding
     * an entry is a deliberate, reviewable act — that is the whole point of the list.
     */
    private static final Map<String, String> ALLOWED = allowlist();

    private static Map<String, String> allowlist() {
        Map<String, String> allowed = new LinkedHashMap<>();
        allowed.put("spire-contract/src/main/java/dev/codespire/contract/port/ScmType.java",
                "Declares the provider-type names themselves — the single source of the wire strings.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/provider/ProviderClients.java",
                "Composition root: maps a provider type to its adapter. Choosing an adapter IS its job.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/ingress/PrUrlParsers.java",
                "Composition root: assembles the per-provider PR-URL parsers; each URL grammar stays in its adapter.");
        allowed.put("spire-review-worker/src/main/java/dev/codespire/worker/adapters/WorkerScmClients.java",
                "Composition root: maps a credential's type to its adapter.");
        allowed.put("spire-review-worker/src/main/java/dev/codespire/worker/adapters/StubScm.java",
                "Dev/test stub. The ports it implements require an ScmType, but the value is never dispatched "
                        + "on — WorkerScmClients injects the stub directly and never resolves it by type.");
        // The gateway's per-provider webhook endpoints. These cannot live in the adapter modules —
        // those are deliberately framework-free, and these are JAX-RS resources — so the gateway is
        // where each provider's endpoint is composed. One thin factory per provider, no shared logic.
        allowed.put("spire-gateway/src/main/java/dev/codespire/gateway/GitHubWebhookResource.java",
                "Composition point: one provider's webhook endpoint. Verification and translation are the "
                        + "adapter ingress's; this only mounts the path and builds it.");
        allowed.put("spire-gateway/src/main/java/dev/codespire/gateway/GitLabWebhookResource.java",
                "Composition point: one provider's webhook endpoint (as above).");
        allowed.put("spire-gateway/src/main/java/dev/codespire/gateway/BitbucketWebhookResource.java",
                "Composition point: one provider's webhook endpoint (as above).");
        allowed.put("spire-gateway/src/main/java/dev/codespire/gateway/WebhookProviders.java",
                "Composition root: enumerates the endpoints above by referencing their own constants, so the "
                        + "shared registry edge validates against them without holding a second list of names.");
        // The context axis. Same rule, same shape of exemption: the roots that CHOOSE a source are
        // allowed to name one; the pipeline that runs the review is not.
        allowed.put("spire-review-worker/src/main/java/dev/codespire/worker/adapters/WorkerContextClients.java",
                "Composition root: maps a context credential's type to its provider.");
        allowed.put("spire-review-worker/src/main/java/dev/codespire/worker/adapters/WorkerContextReferences.java",
                "Composition root: lists the reference extractors. Extraction cannot go through "
                        + "ContextProvider (it runs before credentials are brokered), so naming them here is "
                        + "what keeps DiffWorker and ContextWorker free of any source's syntax.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/context/ContextProviderResource.java",
                "Composition root for the Settings -> Context surface: builds a provider per type to run its "
                        + "connectivity check and preview. Its operator-facing messages name the source the "
                        + "operator configured, which is the point of them.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/context/ContextKeyValidator.java",
                "Composition root: maps a context type to the API path its connectivity check pings.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/operator/OperatorConnects.java",
                "Composition root: maps a platform to the adapter that signs an operator in. Every sign-in "
                        + "URL, scope and token field stays in its own adapter; this only chooses one.");
        // The factory axes. Same rule, same exemption: the roots that CHOOSE an arm may name one.
        allowed.put("spire-run-worker/src/main/java/dev/codespire/runworker/HarnessRegistry.java",
                "Composition root: maps a harness name to its adapter. Choosing an adapter IS its job.");
        allowed.put("spire-run-worker/src/main/java/dev/codespire/runworker/WorkerRuntimes.java",
                "Composition root: produces the RunRuntime arm as a CDI bean. spire-runtime-docker is "
                        + "framework-free, so something in the worker must name it.");
        allowed.put("spire-run-worker/src/main/java/dev/codespire/runworker/KubernetesRuntimeSettings.java",
                "Composition root beside WorkerRuntimes: builds the Kubernetes arm's config from the worker's "
                        + "settings and its own pod (M5). Read only when that arm is selected.");
        allowed.put("spire-run-worker/src/main/java/dev/codespire/runworker/SealCanaryListener.java",
                "The Kubernetes arm's seal canary (M5): a listener only that arm's unit pods probe, so it opens "
                        + "only when that arm is selected. It names the arm to decide whether to listen, nothing else.");
        allowed.put("spire-run-worker/src/main/java/dev/codespire/runworker/WorkerSignInRuntime.java",
                "Composition root: produces the SignInRuntime arm as a CDI bean, exactly as WorkerRuntimes "
                        + "does for RunRuntime. WHICH CLI a sign-in runs is NOT here -- that moved onto "
                        + "HarnessAdapter.signIn() when this guard caught it in the worker, which is the "
                        + "resolution this rule prefers.");
        allowed.put("spire-orchestrator/src/main/java/dev/codespire/orchestrator/factory/FactoryCloneUrls.java",
                "Composition root: maps a provider's API base URL to its clone host. GitHub's cloud API "
                        + "answers on api.github.com while clones go to github.com; a GHE server keeps "
                        + "both on one host. That mapping is provider knowledge and this is its one home.");
        allowed.put("spire-contract/src/main/java/dev/codespire/contract/llm/HarnessTokenReport.java",
                "Declares which token types each harness CAN report, so a run is refused before it spends "
                        + "on a model whose rates are incomplete. Neither preferred resolution is available: "
                        + "the orchestrator decides whether a run may start and has no dependency on the "
                        + "harness tier, so this cannot be a method on an adapter, and there is no "
                        + "composition root between them. It is a lookup keyed by harness name whose default "
                        + "for an UNKNOWN name is every priceable type, so a harness this build has never "
                        + "heard of is refused rather than silently under-priced — the failure mode the "
                        + "neutrality rule exists to prevent cannot occur here. Drift is caught in the "
                        + "adapter's own module by CodexReportsWhatTheContractDeclaresTest.");
        allowed.put("spire-contract/src/main/java/dev/codespire/contract/llm/HarnessPolicy.java", "Restricts the harnesses it lists: "
                + "which key vendor pays them, whether a subscription is allowed, whether they may build. The orchestrator decides "
                + "payment and has no dependency on the harness tier, so this cannot live on an adapter. An unlisted name is not "
                + "constrained here and has no adapter, so the worker refuses it before it runs.");
        addPullRefs(allowed);
        return Collections.unmodifiableMap(allowed);
    }

    /** Harness reviews, step 8: the one file that maps a provider type to its pull ref. */
    private static void addPullRefs(Map<String, String> allowed) {
        allowed.put("spire-contract/src/main/java/dev/codespire/contract/review/PullRefs.java",
                "Maps a provider type to the ref its pull request head is read from. Those two refs are forge "
                        + "facts (the base repository's own pull ref), not a decision core code makes. forType switches "
                        + "on the SCM type to pick one of the two fixed shapes (or none, for Bitbucket) and does nothing "
                        + "else with the provider; the command that carries a ref validates it against those shapes and "
                        + "its own pull request's number, and never looks at a provider.");
    }

    @Test
    void coreModulesNameNoIntegrationProviderOutsideTheAllowlist() {
        List<String> violations = new ArrayList<>();
        for (Path source : coreSources()) {
            String relative = relative(source);
            if (!ALLOWED.containsKey(relative)) {
                violations.addAll(providerNamesIn(source, relative));
            }
        }
        if (!violations.isEmpty()) fail(report(violations));
    }

    /**
     * An allowlist with no expiry silently turns into a set of permanent blanket
     * exemptions: a file gets cleaned up, its entry stays, and the next leak into that
     * same file is waved through. So a dead entry fails too.
     */
    @Test
    void theAllowlistCarriesNoStaleEntries() {
        List<String> stale = new ArrayList<>();
        for (Map.Entry<String, String> entry : ALLOWED.entrySet()) {
            Path source = repoRoot().resolve(entry.getKey());
            if (!Files.isRegularFile(source)) {
                stale.add(entry.getKey() + "\n      file no longer exists — drop the entry");
            } else if (providerNamesIn(source, entry.getKey()).isEmpty()) {
                stale.add(entry.getKey() + "\n      no longer names a provider — drop the entry so the file "
                        + "is protected again");
            }
        }
        if (!stale.isEmpty()) {
            fail("Stale ALLOWED entries in " + CoreIsProviderNeutralTest.class.getSimpleName() + ":\n\n  "
                    + String.join("\n  ", stale)
                    + "\n\nEach exemption must still be earning its place.\n");
        }
    }

    /**
     * Guards the guard. A wrong repo root or a renamed module would make every check
     * above pass by scanning nothing at all — the one failure mode of a check like this
     * that nobody would notice.
     */
    @Test
    void theScanReachesEveryCoreModulesSources() {
        List<Path> sources = coreSources();
        assertTrue(sources.size() > 100, "expected the core modules' sources (~165 files), scanned only " + sources.size());
        for (String module : CORE_MODULES) {
            long scanned = sources.stream().filter(p -> relative(p).startsWith(module + "/")).count();
            assertTrue(scanned >= 5, "only " + scanned + " sources scanned for " + module);
        }
    }

    /** Every code line naming a provider, as {@code path:line} plus the original line. */
    private static List<String> providerNamesIn(Path source, String relative) {
        String original = read(source);
        String[] code = JavaSource.withoutComments(original).split("\n", -1);
        String[] raw = original.split("\n", -1);
        List<String> found = new ArrayList<>();
        for (int i = 0; i < code.length; i++) {
            if (PROVIDER_NAME.matcher(code[i]).find() || HARNESS_NAME.matcher(code[i]).find()) {
                found.add(relative + ":" + (i + 1) + "\n      " + raw[i].strip());
            }
        }
        return found;
    }

    /**
     * The names of harnesses and their vendors. Narrower than {@link #HARNESS_NAME}: it leaves out
     * "kubernetes" and "docker", because the Kubernetes arm and the chart are about Kubernetes.
     */
    private static final Pattern HARNESS_OR_VENDOR_NAME =
            Pattern.compile("(?i)(codex|opencode|claude[-_]?code|anthropic|openai|chatgpt)");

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

    @Test
    void aShortHarnessNameDoesNotMatchTheProjectsOwnName() {
        // "pi" unanchored matches spire, api and pipeline. PROVIDER_NAME is deliberately unanchored,
        // so a naive extension would fail the build on this repository's own module names.
        assertFalse(HARNESS_NAME.matcher("spire-orchestrator").find());
        assertFalse(HARNESS_NAME.matcher("String apiHost()").find());
        assertFalse(HARNESS_NAME.matcher("CommandDispatcher pipeline").find());
        assertFalse(HARNESS_NAME.matcher("ReviewPipeline pipeline = new ReviewPipeline();").find());
        assertFalse(HARNESS_NAME.matcher("int pid = process.pid();").find());

        // …while still catching a real leak, in each of its qualified forms.
        assertTrue(HARNESS_NAME.matcher("new PiHarness()").find());
        assertTrue(HARNESS_NAME.matcher("import dev.codespire.harness.pi.PiAdapter;").find());
        assertTrue(HARNESS_NAME.matcher("case \"pi\" ->").find());
        assertTrue(HARNESS_NAME.matcher("if (type == HarnessType.PI) {").find());
        assertTrue(HARNESS_NAME.matcher("String image = \"spire-agent-codex:latest\";").find());
        assertTrue(HARNESS_NAME.matcher("HarnessType.CLAUDE_CODE").find());
        assertTrue(HARNESS_NAME.matcher("new DockerRunRuntime()").find());
        assertTrue(HARNESS_NAME.matcher("KubernetesRunRuntime").find());
        // The arm's package is runtime.k8s: an import of one of its types names no "kubernetes" at all.
        assertTrue(HARNESS_NAME.matcher("import dev.codespire.runtime.k8s.UnitRefused;").find());
        assertFalse(HARNESS_NAME.matcher("String k8sless = \"x\";").find());
    }

    private static String report(List<String> violations) {
        StringBuilder message = new StringBuilder();
        message.append(violations.size()).append(" provider-specific reference(s) in a core module:\n\n");
        violations.forEach(violation -> message.append("  ").append(violation).append("\n"));
        message.append("""

                Core modules (spire-contract, spire-orchestrator, spire-review-worker, spire-gateway,
                spire-run-worker) must not name an SCM or context provider, a harness arm, or a run
                runtime. A provider-dependent decision in shared code means every later edit to that
                file risks silently breaking the other providers, on one platform, in production.
                Comments are exempt — documenting WHY a neutral design exists is encouraged.

                Resolve one of these ways, in order of preference:

                  1. State the difference as a neutral capability on the SPI port and let each
                     adapter satisfy it. IdentitySource.whoamiOrValidate(workspace) is the worked
                     example: Bitbucket's access tokens cannot call /user, so the Bitbucket
                     adapter overrides the method with its own fallback and the caller asks one
                     question without learning which providers behave which way.
                  2. Move the choice into a composition root that already selects adapters
                     (ProviderClients / WorkerScmClients) and return a neutral result.
                  3. Only if neither fits: add the file to ALLOWED with a one-line reason, making
                     the exemption explicit and reviewable.
                """);
        return message.toString();
    }

    private static Path repoRoot() {
        String root = System.getProperty("spire.repoRoot");
        if (root == null || root.isBlank()) {
            throw new IllegalStateException("spire.repoRoot is unset — the Gradle test task must pass it "
                    + "(see spire-arch/build.gradle.kts)");
        }
        return Path.of(root);
    }

    private static List<Path> coreSources() {
        List<Path> sources = new ArrayList<>();
        for (String module : CORE_MODULES) {
            Path main = repoRoot().resolve(module).resolve("src/main/java");
            if (!Files.isDirectory(main)) {
                throw new IllegalStateException("Not a source directory: " + main
                        + " — has the module been renamed? Update CORE_MODULES.");
            }
            try (Stream<Path> tree = Files.walk(main)) {
                tree.filter(path -> path.toString().endsWith(".java")).forEach(sources::add);
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot walk " + main, e);
            }
        }
        return sources;
    }

    private static String relative(Path source) {
        return repoRoot().relativize(source).toString().replace('\\', '/');
    }

    private static String read(Path source) {
        try {
            return Files.readString(source);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + source, e);
        }
    }
}
