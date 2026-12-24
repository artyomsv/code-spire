package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;
import java.util.HashMap;
import org.eclipse.jgit.api.errors.GitAPIException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The publisher sidecar.
 *
 * <p><b>This is the only part of a run unit holding a git write credential.</b> Its safety rests on
 * four properties, each asserted by a test somewhere in this repository rather than by this comment:
 *
 * <ul>
 *   <li>it never mounts or reads {@code /workspace} — asserted against a real daemon in
 *       {@code DockerRunRuntimeIT.thePublisherCannotSeeTheAgentsWorkspace};</li>
 *   <li>{@code /handoff} is read-only to it — {@code DockerRunRuntimeIT.handoffIsReadOnlyToThePublisher},
 *       which is the test that caught the read-only mount not being read-only at all;</li>
 *   <li>it works only in its own clone, made by {@link PublishRepo} from the remote;</li>
 *   <li>it never checks out a working tree, so nothing the agent authored becomes a file here.</li>
 * </ul>
 *
 * <p>Configuration is environment-only and validated once, before the clone — see
 * {@link PublisherConfig} for what is refused and why.
 */
public final class PublisherMain {

    /** The agent's last act. Only needed where the runtime has no native sidecar termination. */
    static final String DONE_SENTINEL = "DONE";

    /** The agent has ended already, so its handoff is complete and no DONE is waited for (Kubernetes). */
    static final String AGENT_ENDED = "--agent-ended";

    private static final long POLL_MILLIS = 1_000;

    private PublisherMain() {
    }

    public static void main(String[] args) throws Exception {
        List<String> arguments = List.of(args);
        if (!arguments.isEmpty() && !arguments.equals(List.of(AGENT_ENDED))) {
            new OutcomeWriter().failed("PUBLISHER_MISCONFIGURED", "The only argument is " + AGENT_ENDED);
            System.exit(2);
            return;
        }
        if (arguments.isEmpty()) {
            run(PublicationPolicy.Mode.AUTOMATIC);
        } else {
            runAfterTheAgent();
        }
    }

    static void run(PublicationPolicy.Mode mode) throws Exception {
        run(mode, PublisherMain::publish);
    }

    /** Always the automatic policy: a held or permitted publication is never one of an agent that has just ended. */
    private static void runAfterTheAgent() throws Exception {
        run(PublicationPolicy.Mode.AUTOMATIC, (config, automatic, outcome) -> publishEnded(config, outcome));
    }

    /** A held build whose agent has ended: the gate alone, in one pass ({@link EndedGate}). The policy stays held. */
    static void runHeldAfterTheAgent() throws Exception {
        GateUpload upload = GateUpload.startedNow(System.getenv());
        run(PublicationPolicy.Mode.HELD, (config, held, outcome) -> gateEnded(new Gated(config, held, upload), outcome));
    }

    /** A held build whose agent has ended, and what its gate does for the build store. */
    record Gated(PublisherConfig config, PublicationPolicy policy, GateUpload upload) {
    }

    /** One way to publish, as an exit code. */
    @FunctionalInterface
    private interface Publication {
        int publish(PublisherConfig config, PublicationPolicy policy, OutcomeWriter outcome);
    }

    private static void run(PublicationPolicy.Mode mode, Publication how) throws Exception {
        // Before the config, so a corporate deployment gets the same transport the init clone
        // got. The push is the other git call that meets the proxy, and it is the one whose
        // failure costs an entire agent run.
        CorporateTransport.apply(System.getenv());
        PublisherConfig config;
        PublicationPolicy publication;
        try {
            config = PublisherConfig.fromEnv(System.getenv());
            publication = PublicationPolicy.fromEnv(mode, System.getenv());
        } catch (IllegalStateException e) {
            // A refusal names the variable, never its value.
            new OutcomeWriter().failed("PUBLISHER_MISCONFIGURED", e.getMessage());
            System.exit(2);
            return;
        }
        OutcomeWriter outcome =
                new OutcomeWriter(System.out, config.credential().username(), config.credential().secret())
                        .hiding(StoreSettings.secretsIn(System.getenv()));
        int exitCode = mode == PublicationPolicy.Mode.PERMITTED
                ? publishPermitted(System.getenv(), new Permitted(config, publication), outcome)
                : how.publish(config, publication, outcome);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    /**
     * A permitted publication may read its build from the build store; nothing is pushed when it cannot be read. The
     * download ends before the permit does, whenever this container started. Else a store that hangs would look like a
     * permit that ran out, and that ends the delivery for good.
     */
    static int publishPermitted(Map<String, String> env, Permitted publication, OutcomeWriter outcome) {
        PublisherConfig config = publication.config();
        Map<String, String> limited = new HashMap<>(env);
        limited.put(StoreBudget.UNTIL, String.valueOf(publication.permit().endOfReading().getEpochSecond()));
        int fetched = StoredHandoff.fetchOrReport(limited,
                new StoredHandoff.Wanted(publication.permit().head(), config.handoffDir()), outcome);
        return fetched != 0 ? fetched : publish(config, publication.permit(), outcome);
    }

    /** What is published, and the permit for it. */
    record Permitted(PublisherConfig config, PublicationPolicy permit) {
    }

    /** One publication from start to finish, as an exit code; separated from {@link #run} so a test can drive it. */
    static int publish(PublisherConfig config, PublicationPolicy publication, OutcomeWriter outcome) {
        PublicationPolicy.Mode mode = publication.mode();
        int exitCode = 0;
        try (PublishRepo repo = PublishRepo.cloneBranch(config.remoteUri(), config.baseBranch(),
                Files.createTempDirectory("spire-publish-clone-"), config.credential());
             StoreBundle bundle = StoreBundle.of(config, publication, repo)) {

            PublishCycle cycle = new PublishCycle(repo, config.baseCommit(), config.branch(),
                    config.protectedPaths(), config.bundleMaxBytes(), config.credential(), outcome, publication,
                    config.landingBranch());

            HandoffWatcher watcher = new HandoffWatcher(config.handoffDir());
            boolean carryOn = true;
            while (mode != PublicationPolicy.Mode.PERMITTED && carryOn && agentStillRunning(config.handoffDir())) {
                carryOn = drain(watcher, cycle);
                if (carryOn) {
                    Thread.sleep(POLL_MILLIS);
                }
            }
            if (carryOn) {
                // The agent is gone; take whatever it wrote in its last moments before exiting.
                carryOn = drain(watcher, cycle);
            }
            if (carryOn && mode == PublicationPolicy.Mode.HELD) {
                cycle.reportEmpty();
            }
            if (mode == PublicationPolicy.Mode.HELD) {
                // A plan step's decisions travel beside its checkpoint (M4 slice 3), and a refused build's summary says
                // what the agent left (artyomsv/code-spire#694); the entrypoint hands it over before each bundle, so it is
                // there when a refusal ends this loop before DONE. A missing or refused summary is never a failure.
                HandoffReport.stepSummary(config.handoffDir(), outcome);
            }
            if (!carryOn || !cycle.finish()) {
                exitCode = 1;
            } else {
                bundle.report(cycle.checkpoint(), outcome);
                if (mode == PublicationPolicy.Mode.AUTOMATIC && cycle.sawNoBundle()) {
                    // Said, so a failed run can say that nothing was pushed. Silence can also be a lost log.
                    outcome.nothingToPublish();
                }
            }
        } catch (IOException | GitAPIException | InterruptedException | RuntimeException e) {
            // The process boundary: every failure that reaches here is reported on stdout as the
            // run worker expects, then the sidecar exits non-zero. Each source is named -- the clone,
            // the temp directory, the poll sleep, the watcher, and anything the cycle raises --
            // rather than caught as Exception, so a new checked type cannot slip in unannounced.
            outcome.failed("PUBLISHER_FAILED", e.getClass().getSimpleName() + ": " + e.getMessage());
            exitCode = 1;
        } finally {
            // Runs on BOTH paths. System.exit inside the catch skipped this block, so a failed
            // publisher held its pack windows open on the way out.
            PublishRepo.releaseAllPackWindows();
        }
        return exitCode;
    }

    /** {@link #publish} for an agent that has ended: one pass over its whole handoff ({@link EndedHandoff}). */
    static int publishEnded(PublisherConfig config, OutcomeWriter outcome) {
        try (PublishRepo repo = PublishRepo.cloneBranch(config.remoteUri(), config.baseBranch(),
                Files.createTempDirectory("spire-publish-clone-"), config.credential())) {
            PublishCycle cycle = new PublishCycle(repo, config.baseCommit(), config.branch(),
                    config.protectedPaths(), config.bundleMaxBytes(), config.credential(), outcome,
                    PublicationPolicy.automatic(), config.landingBranch());
            return EndedHandoff.publish(config.handoffDir(), cycle) ? 0 : 1;
        } catch (IOException | GitAPIException | RuntimeException e) {
            // The same process boundary as publish above.
            outcome.failed("PUBLISHER_FAILED", e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        } finally {
            PublishRepo.releaseAllPackWindows();
        }
    }

    /** {@link #publish} for a held build whose agent has ended: its checkpoint, and never a push. */
    static int gateEnded(Gated build, OutcomeWriter outcome) {
        PublisherConfig config = build.config();
        PublicationPolicy held = build.policy();
        if (held.mode() != PublicationPolicy.Mode.HELD) {
            throw new IllegalArgumentException("only a held publication is gated after its agent");
        }
        try (PublishRepo repo = PublishRepo.cloneBranch(config.remoteUri(), config.baseBranch(),
                Files.createTempDirectory("spire-publish-clone-"), config.credential());
             StoreBundle bundle = build.upload().bundleOf(config, held, repo)) {
            PublishCycle cycle = new PublishCycle(repo, config.baseCommit(), config.branch(),
                    config.protectedPaths(), config.bundleMaxBytes(), config.credential(), outcome, held,
                    config.landingBranch());
            if (!EndedGate.gate(config.handoffDir(), cycle, outcome)) {
                return 1;
            }
            build.upload().run(bundle, cycle.checkpoint(), outcome);
            return 0;
        } catch (IOException | GitAPIException | RuntimeException e) {
            // The same process boundary as publish above.
            outcome.failed("PUBLISHER_FAILED", e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        } finally {
            PublishRepo.releaseAllPackWindows();
        }
    }

    private static boolean drain(HandoffWatcher watcher, PublishCycle cycle) throws IOException {
        boolean[] carryOn = {true};
        watcher.poll(bundle -> {
            if (carryOn[0]) {
                carryOn[0] = cycle.handle(bundle);
            }
        });
        return carryOn[0];
    }

    /**
     * Whether the agent is still working.
     *
     * <p>The one platform-dependent part. Where the runtime declares {@code nativeSidecar},
     * Kubernetes terminates this container when the agent exits and the loop simply ends. Where it
     * does not — Docker — the agent's last act is to write the sentinel, and this watches for it.
     */
    private static boolean agentStillRunning(Path handoff) {
        return !Files.exists(handoff.resolve(DONE_SENTINEL));
    }
}
