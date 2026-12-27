package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkDraftBinding;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyUnitSpec;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTestProfile;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.eclipse.microprofile.config.ConfigProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * A whole worker on a real broker, a real database and {@link BlockingArm}: commands arrive on the lanes' topics, and
 * each run works until the test ends it. The launcher is the real one; only the unit it is given is made here.
 */
abstract class BuildSlotsCase {

    static final String BUILD_LANE = "run-commands-in";

    static final String REVIEW_LANE = "review-runs-in";

    static final String CONTROL_LANE = "run-control-in";

    /**
     * The lanes read topics and groups of their own from the start, so a test misses no command and reads no other's. Only the
     * control lane needs a setting for that: the two lanes that bring runs read from the start in production too.
     */
    public static class OneSlot implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            String own = "-TEST-" + UUID.randomUUID();
            Map<String, String> overrides = new HashMap<>();
            for (String lane : List.of(BUILD_LANE, REVIEW_LANE, CONTROL_LANE)) {
                overrides.put("mp.messaging.incoming." + lane + ".topic", lane + own);
                overrides.put("mp.messaging.incoming." + lane + ".group.id", lane + own);
            }
            overrides.put("mp.messaging.incoming." + CONTROL_LANE + ".auto.offset.reset", "earliest");
            return overrides;
        }

        @Override
        public Set<Class<?>> getEnabledAlternatives() {
            return Set.of(BlockingArm.class);
        }
    }

    public static class TwoSlots extends OneSlot {
        @Override
        public Map<String, String> getConfigOverrides() {
            Map<String, String> overrides = super.getConfigOverrides();
            overrides.put("spire.run.build-concurrency", "2");
            return overrides;
        }
    }

    /** Not injected as {@link BlockingArm}: it is no bean in the applications of the other tests. */
    @Inject
    RunRuntime runtime;

    @Inject
    WorkRunStore runs;

    @Inject
    RunRegistry registry;

    @Inject
    DataSource dataSource;

    @Inject
    ObjectMapper mapper;

    BlockingArm arm;

    /** Makes the commands; its fake workers are not used. */
    HeldBuildFixture commands;

    @BeforeEach
    void wire() {
        arm = (BlockingArm) runtime;
        arm.forgetEverything();
        commands = new HeldBuildFixture(runs, null, (HeldBuildUsers) null);
        QuarkusMock.installMockForType(launcher(), RunLauncher.class);
        QuarkusMock.installMockForType(successors(), HeldUnitSuccessors.class);
    }

    private RunLauncher launcher() {
        RunLauncher launcher = RunLauncherTest.launcher(arm, new RunLauncherTest.FakeAdapter());
        launcher.builder = new RunUnitBuilder() {
            @Override
            BuiltUnit built(RunCommand.ExecuteRun command, RunCommand wrapper, HarnessAdapter adapter) {
                return BuiltUnit.direct(HeldBuildFixture.unit(command.runId()));
            }
        };
        return launcher;
    }

    private static HeldUnitSuccessors successors() {
        return new HeldUnitSuccessors() {
            @Override
            public VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun held, RunCommand.VerifyWork command) {
                return HeldBuildFixture.verifyUnitOf(command);
            }

            @Override
            public RunUnitSpec publication(RunUnitSpec held, RunCommand.ExecuteWorkRun original,
                    RunCommand.PublishWorkRun request) {
                return held;
            }
        };
    }

    @AfterEach
    void cleanUp() throws Exception {
        endEverything();
        for (String id : commands.ids) {
            for (String table : HeldBuildCase.TABLES) {
                delete(table, id);
            }
            LiveSecrets.forget(id);
            LiveSecrets.forget(id + WorkRunWorker.PUBLICATION_SECRETS);
        }
    }

    void endEverything() throws Exception {
        await(() -> {
            arm.working.forEach(arm::end);
            return arm.working.isEmpty() && registry.size() == 0;
        });
    }

    private void delete(String table, String runId) throws SQLException {
        try (Connection c = dataSource.getConnection();
                PreparedStatement ps = c.prepareStatement("DELETE FROM runworker." + table + " WHERE run_id=?")) {
            ps.setString(1, runId);
            ps.executeUpdate();
        }
    }

    /** Longer than elsewhere: the first command of an application also waits for its topic and its consumer group. */
    static void await(BooleanSupplier happened) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (!happened.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "TEST waited 60 s for something that never happened");
            Thread.sleep(20);
        }
    }

    void send(String lane, RunCommand command) throws Exception {
        String topic = ConfigProvider.getConfig().getValue("mp.messaging.incoming." + lane + ".topic", String.class);
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, brokers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class))) {
            producer.send(new ProducerRecord<>(topic, command.runId(), mapper.writeValueAsString(command)))
                    .get(30, TimeUnit.SECONDS);
        }
    }

    static String brokers() {
        return ConfigProvider.getConfig().getValue("kafka.bootstrap.servers", String.class);
    }

    /** A check of a build that waits for it. */
    RunCommand.VerifyWork check() {
        return HeldBuildFixture.checkOf(waitingBuild());
    }

    RunCommand.ExecuteWorkRun waitingBuild() {
        RunCommand.ExecuteWorkRun build = commands.waiting();
        arm.units.add(build.runId());
        return build;
    }

    RunCommand.ExecuteRun fix() {
        return commands.command().execution();
    }

    RunCommand.ExecuteWorkDraftRun draft() {
        RunCommand.ExecuteRun like = commands.command().execution();
        UUID attempt = UUID.randomUUID();
        RunCommand.ExecuteRun execution = new RunCommand.ExecuteRun(like.runId(), like.repo(), like.remoteUri(),
                like.baseBranch(), like.baseCommit(), RunCommand.ExecuteWorkDraftRun.DRAFT_BRANCH_PREFIX + attempt,
                like.prompt(), like.harness(), like.model(), like.agentImage(), List.of(), 60, like.scmCredential(),
                like.harnessCredential());
        return new RunCommand.ExecuteWorkDraftRun(like.runId(), execution,
                new WorkDraftBinding("TEST-item", 1, attempt, WorkDraftBinding.Kind.SPEC, "d".repeat(64)));
    }

    RunCommand.ExecuteReviewRun review() {
        RunCommand.ExecuteReviewRun review = ReviewLaneDeliveryTest.command();
        commands.ids.add(review.runId());
        return review;
    }

    /** What {@link BlockingArm} calls the work of a command. */
    static String nameOf(RunCommand command) {
        return command instanceof RunCommand.VerifyWork check ? check.attemptId().toString() : command.runId();
    }
}
