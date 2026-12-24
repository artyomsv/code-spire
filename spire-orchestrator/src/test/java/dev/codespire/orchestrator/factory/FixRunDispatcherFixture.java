package dev.codespire.orchestrator.factory;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.caps.CapRefusal;
import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.caps.SpendGate;
import dev.codespire.orchestrator.llm.LlmModelPricer;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.readmodel.FindingProjection;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The fakes and the happy path every {@code FixRunDispatcher} unit test starts from, shared so a suite split by
 * subject does not copy them.
 *
 * <p>Every collaborator is faked, and every method a fake carries that this path does not reach throws — an
 * un-overridden one opens a real {@code DataSource} from a unit test, and this project has hit that ten times.
 */
abstract class FixRunDispatcherFixture {

    static final String REVIEW = "review::acme/web#412";
    static final String THREAD = "thread-aaa";
    static final String COMMENT = "comment-777";
    static final RepoRef REPO = new RepoRef("acme", "web");
    static final UUID CREDENTIAL_ID = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    static final int SECRET_VERSION = 7;

    // --- what the fakes are told to answer -------------------------------------------------

    FixDispatch.Plan plan = new FixDispatch.Planned("run::github:acme/web:" + THREAD + ":1",
            "feature/login", "feature/login", "cafe1234", "develop", ScmType.GITHUB, "acme", "web");
    Optional<String> existingClaim = Optional.empty();
    SpendGate.Decision cap = SpendGate.Decision.of(CapRefusal.allow());
    boolean rowAccepted = true;
    RunLaunch.Outcome launchOutcome = new RunLaunch.Dispatched();
    Optional<ScmProvider> account = Optional.of(machineAccount());
    HarnessCredentialPool.Selection selection =
            new HarnessCredentialPool.Selection.Chosen(new HarnessCredentialPool.PoolMember(
                    CREDENTIAL_ID, "pool-1", "openai", "https://example.invalid",
                    "TEST-harness-key-do-not-print", SECRET_VERSION));
    boolean switchedOn = true;
    BuildDefaults.Defaults setup = buildSetup("codex", null, PayWith.API_KEY);
    boolean priceable = true;

    /** The seat a fix paid with a subscription gets; empty when every seat rests until {@link #SEAT_BACK}. */
    Optional<HarnessCredentialPool.PoolMember> seat = Optional.empty();
    static final java.time.Instant SEAT_BACK = java.time.Instant.parse("2027-01-01T00:00:00Z");
    Optional<FindingProjection.FixSpec> spec = Optional.of(new FindingProjection.FixSpec(
            77L, "src/Foo.java", 44, 48, "HIGH", "correctness",
            "the lock is taken in the opposite order here", "take them in the declared order"));

    // --- what the fakes recorded -----------------------------------------------------------

    final List<RunCommand.ExecuteRun> launched = new ArrayList<>();
    final List<FactoryRunProjection.QueuedRun> rows = new ArrayList<>();
    final List<String> order = new ArrayList<>();
    final List<String> claimsChecked = new ArrayList<>();
    final List<String> plannedFor = new ArrayList<>();
    final List<Optional<String>> keyKindsAsked = new ArrayList<>();
    final List<String> handedOver = new ArrayList<>();
    final List<String> capsAsked = new ArrayList<>();

    /** The repository's internet setting; null is as installed. */
    dev.codespire.contract.work.AgentInternet internet;

    /** What the run worker last read for the harness; null means nothing was, so the tag is used. */
    String pinned;

    FixRunDispatcher dispatcher() {
        FixRunDispatcher dispatcher = new FixRunDispatcher();
        dispatcher.fixes = new FixSettings() {
            @Override
            public Settings get(UUID repository) {
                return new Settings(1, switchedOn, "TEST-operator", null);
            }
        };
        dispatcher.builds = new BuildDefaults() {
            @Override
            public Defaults get(UUID repository) {
                return setup;
            }
        };
        dispatcher.funding = funding();
        dispatcher.plans = new FixDispatch() {
            @Override
            public Plan plan(String reviewId, String threadRef, RepoRef repo) {
                plannedFor.add(reviewId + "|" + threadRef + "|" + repo.workspace() + "/" + repo.slug());
                return plan;
            }
            // The real one takes a database lock: the factory never owns these pull requests (artyomsv/code-spire#623).
            @Override public boolean ownedByFactory(String reviewId) { return false; }
        };
        dispatcher.reviews = new dev.codespire.orchestrator.TestRepositoryProjection();
        dispatcher.runs = new FactoryRunProjection() {
            @Override
            protected void push(String runId) {
                // This plain unit-test fake must never reach the live feed or its database read.
                throw new AssertionError("unexpected live broadcast");
            }

            @Override
            public Optional<String> fixRunFor(String reviewId, String commentId) {
                // The review is recorded too: the claim is scoped to it, and a fake that dropped
                // the scope would let the unscoped key pass this suite.
                claimsChecked.add(reviewId + "|" + commentId);
                return existingClaim;
            }

            @Override
            public boolean queued(QueuedRun row, String taskSummary, java.util.UUID repositoryId) {
                order.add("row");
                rows.add(row);
                return rowAccepted;
            }

            // Neighbours this path must not reach. A dispatch that recorded an outcome here would be
            // writing a state the run itself has not reported yet.
            @Override
            public void dispatchFailed(String runId, String detail) {
                throw new AssertionError("the launch records failures, not the dispatcher");
            }

            @Override
            public void dispatchUncertain(String runId, String detail) {
                throw new AssertionError("the launch records failures, not the dispatcher");
            }
        };
        dispatcher.findings = new FindingProjection() {
            @Override
            public Optional<FixSpec> specFor(String reviewId, long findingId) {
                return spec;
            }

            @Override
            public Optional<TargetFinding> findByThread(String reviewId, String threadRef) {
                throw new AssertionError("the saga resolves the target; the dispatch is handed it");
            }
        };
        dispatcher.machineAccounts = new MachineAccounts() {
            @Override
            public Optional<ScmProvider> resolve(java.util.UUID repositoryId) {
                return account;
            }
        };
        dispatcher.internet = new AgentInternetSettings() {
            @Override
            public Settings get(java.util.UUID repositoryId) {
                return new Settings(1, internet, "TEST-operator", null);
            }
        };
        dispatcher.credentials = new RunCredentials() {
            @Override
            public String packScm(String runId, String username, String secret) {
                return "TEST-packed-scm:" + runId;
            }

            @Override
            public String packHarness(String runId, String apiKey) {
                handedOver.add(apiKey);
                return "TEST-packed-harness:" + runId;
            }
        };
        dispatcher.config = config();
        dispatcher.launch = new RunLaunch() {
            @Override
            public Outcome launch(RunCommand.ExecuteRun command) {
                order.add("launch");
                launched.add(command);
                return launchOutcome;
            }
        };
        return dispatcher;
    }

    /** The real funding rules over fakes, so a fix is refused and paid as a build is. */
    private RunFunding funding() {
        RunFunding funding = new RunFunding();
        funding.pool = new HarnessCredentialPool() {
            // Both picks overridden; left to the real ones they would open a database.
            @Override
            public Selection select(Optional<String> keyKind) {
                order.add("credential");
                keyKindsAsked.add(keyKind);
                return selection;
            }

            @Override
            public Optional<PoolMember> selectSubscription(String harness) {
                order.add("seat");
                return seat;
            }
        };
        funding.seatRests = new SeatRestStore() {
            @Override
            public PoolHealth seatHealth(String harness) {
                return new PoolHealth(1, 0, 1, SEAT_BACK, 0, null, 0);
            }
        };
        funding.catalogues = new HarnessCatalogues() {
            // The real one reads the database; this plain unit test answers what the worker last read.
            @Override
            public Admission admit(String harness, String model, String effort) {
                return new Admission("TEST-refused".equals(effort) ? "effort_not_offered" : null,
                        pinned != null ? pinned : "spire-agent-codex:1");
            }
        };
        funding.pricer = new LlmModelPricer() {
            @Override
            public List<dev.codespire.contract.review.TokenType> unpricedTypes(String model, String harness) {
                return priceable ? List.of() : List.of(dev.codespire.contract.review.TokenType.OUTPUT);
            }
        };
        funding.models = new dev.codespire.orchestrator.llm.LlmModelRegistry() {
            @Override public boolean isDisabled(String model) { return false; }
        };
        funding.spend = new SpendGate() {
            @Override
            public Decision decide() {
                capsAsked.add("cap");
                return cap;
            }
        };
        return funding;
    }

    static BuildDefaults.Defaults buildSetup(String harness, String effort, String payWith) {
        return new BuildDefaults.Defaults(3, "main", harness, "TEST-model", effort, payWith, List.of(),
                BuildDefaults.DEFAULT_VERIFY_SECONDS, "TEST-operator", null, BuildDefaults.COMPOSED);
    }

    /** A signed-in seat whose stored file holds a refresh token, which no agent may get. */
    static HarnessCredentialPool.PoolMember signedInSeat() {
        return new HarnessCredentialPool.PoolMember(CREDENTIAL_ID, "TEST-seat", "codex", "https://example.invalid",
                "{\"tokens\":{\"access_token\":\"TEST-access\",\"refresh_token\":\"TEST-refresh\",\"account_id\":\"TEST-account\"}}",
                SECRET_VERSION);
    }

    private FactoryConfig config() {
        return new FactoryConfig() {
            @Override
            public Map<String, String> agentImage() {
                return Map.of("codex", "spire-agent-codex:1");
            }

            @Override
            public long wallClockSeconds() {
                return 900;
            }

            @Override
            public long reviewWallClockSeconds() {
                return 900;
            }
            @Override public long reviewWallClockMaxSeconds() { return 1800; }

            @Override
            public Fix fix() {
                return new Fix() {
                    // Only the upgrade reads these two; a fix that asked them would run on the old configuration.
                    @Override
                    public Optional<String> harness() {
                        throw new AssertionError("a fix runs on the build setup");
                    }

                    @Override
                    public Optional<String> model() {
                        throw new AssertionError("a fix runs on the build setup");
                    }
                };
            }
        };
    }

    private static ScmProvider machineAccount() {
        return new ScmProvider(UUID.randomUUID(), "factory", "github", "https://api.github.com", "bearer", null, "TEST-machine-secret", "spire-machine", true, List.of(),
                null, null, ProviderRole.FACTORY);
    }

    static FindingProjection.TargetFinding finding() {
        return new FindingProjection.TargetFinding(77L, 2, "src/Foo.java", 44, 48, "HIGH", null,
                "review");
    }

    FixRunDispatcher.Result dispatch() {
        return dispatcher().dispatch(REVIEW, REPO, THREAD, COMMENT, finding());
    }

    void resetToTheHappyPath() {
        plan = new FixDispatch.Planned("run::github:acme/web:" + THREAD + ":1", "feature/login",
                "feature/login", "cafe1234", "develop", ScmType.GITHUB, "acme", "web");
        existingClaim = Optional.empty();
        cap = SpendGate.Decision.of(CapRefusal.allow());
        rowAccepted = true;
        launchOutcome = new RunLaunch.Dispatched();
        account = Optional.of(machineAccount());
        selection = new HarnessCredentialPool.Selection.Chosen(new HarnessCredentialPool.PoolMember(
                CREDENTIAL_ID, "pool-1", "openai", "https://example.invalid",
                "TEST-harness-key-do-not-print", SECRET_VERSION));
        switchedOn = true;
        setup = buildSetup("codex", null, PayWith.API_KEY);
        seat = Optional.empty();
        priceable = true;
        spec = Optional.of(new FindingProjection.FixSpec(77L, "src/Foo.java", 44, 48, "HIGH",
                "correctness", "the lock is taken in the opposite order here",
                "take them in the declared order"));
        launched.clear();
        rows.clear();
        order.clear();
        claimsChecked.clear();
        plannedFor.clear();
        keyKindsAsked.clear();
        handedOver.clear();
        capsAsked.clear();
    }
}
