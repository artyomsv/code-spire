package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.runtime.LaneWork;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.docker.DockerRunRuntime;
import dev.codespire.runtime.k8s.KubernetesRuntimeConfig;
import io.fabric8.kubernetes.client.utils.Serialization;
import io.quarkus.runtime.configuration.DurationConverter;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.source.yaml.YamlConfigSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The record ages in application.yml against the times of the real arms, which on the cluster are in the same file. No other
 * test reads both, so a longer time would only show when a worker refuses to start.
 */
class RunAckBudgetShippedTest {

    private static final String INCOMING = "mp.messaging.incoming.";

    private static final String MAX_AGE = ".throttled.unprocessed-record-max-age.ms";

    private static final Path VALUES = TestImages.repoRoot().resolve("deploy/helm/spire/values.yaml");

    private static final Path GUIDE = TestImages.repoRoot().resolve("deploy/README.md");

    private SmallRyeConfig shipped;

    /** What an operator added to the publish timeout. */
    private Duration morePublishTime = Duration.ZERO;

    /** Only the file: with the environment as a source, a variable of the machine would replace a default. */
    @BeforeEach
    void theFileAlone() throws IOException {
        shipped = new SmallRyeConfigBuilder().addDefaultInterceptors()
                .withSources(new YamlConfigSource(RunAckBudget.class.getResource("/application.yml"))).build();
    }

    @Test
    void theShippedRecordAgesOutliveTheShippedTimesOnKubernetes() {
        RunAckBudget budget = budget(clusterArm());
        assertTrue(budget.runtime.refusalOf(LaneWork.HELD_BUILD).isEmpty(), "a held build needs the longest age");
        assertTrue(budget.buildLane.isOn(), "a lane that is off is not checked");

        assertDoesNotThrow(() -> budget.check(null));
    }

    /** A permit there waits for a check, the pull of the publisher image and the publication. */
    @Test
    void theShippedRecordAgesOutliveTheTimesOnDocker() {
        RunAckBudget budget = budget(new DockerRunRuntime());
        assertTrue(budget.runtime.refusalOf(LaneWork.HELD_BUILD).isEmpty(), "a held build needs the longest age");

        assertDoesNotThrow(() -> budget.check(null));
    }

    @Test
    void theChartsDrainTimeCoversTheLongestRunThatTheGuideNames() throws IOException {
        long longest = budget(clusterArm()).longestRun().toSeconds();

        assertEquals(5973, longest);
        assertTrue(Files.readString(GUIDE).contains("The longest run is 5973 seconds"));
        assertTrue(chartsDrain() >= longest, "the worker would refuse to start");
    }

    /** The guide and the upgrade notes name 57 seconds as the most that needs no other change. */
    @Test
    void aWaitOf57SecondsForTheBrokerNeedsNoOtherChange() throws IOException {
        RunAckBudget budget = budget(clusterArm());
        budget.resultAckSeconds = 57;

        assertEquals(chartsDrain(), budget.longestRun().toSeconds(), "one second more, and the worker refuses to start");
        assertDoesNotThrow(() -> budget.check(null));
        assertTrue(Files.readString(GUIDE).contains("Up to 57 seconds there need no other change"));
    }

    /** They name 105 too, for the record age of the review lane. */
    @Test
    void aLongerWaitForTheBrokerNeedsALongerRecordAge() {
        RunAckBudget budget = budget(clusterArm());
        budget.resultAckSeconds = 105;
        assertDoesNotThrow(() -> budget.check(null));

        budget.resultAckSeconds = 106;
        assertRefusedFor(RunAckBudget.REVIEW_CHANNEL, budget);
    }

    /** 600 s more, two times: the rule of the wall clock, the hold and 300 s would take 6900. */
    @Test
    void aRaisedPublishTimeNeedsTheRecordAgeOfTheLongestBuild() {
        morePublishTime = Duration.ofSeconds(600);
        RunAckBudget budget = budget(clusterArm());
        budget.controlMaxAgeMs = Duration.ofHours(1).toMillis();
        budget.maxAgeMs = Duration.ofSeconds(7172).toMillis();
        assertRefusedFor(RunAckBudget.WORK_CHANNEL, budget);

        budget.maxAgeMs = Duration.ofSeconds(7173).toMillis();
        assertDoesNotThrow(() -> budget.check(null));
    }

    private static void assertRefusedFor(String channel, RunAckBudget budget) {
        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> budget.check(null));
        assertTrue(refusal.getMessage().contains(channel), refusal.getMessage());
    }

    private static long chartsDrain() throws IOException {
        JsonNode chart = Serialization.unmarshal(Files.readString(VALUES), JsonNode.class);
        return chart.path("runWorker").path("drainSeconds").asLong();
    }

    /** The numbers that deploy/README.md gives for a worker that only reviews, and as the least of all. */
    @Test
    void theGuideNamesTheLeastDrainOfAReviewWorkerAndOfASignIn() throws IOException {
        String guide = Files.readString(GUIDE);
        RunAckBudget budget = budget(clusterArm());
        budget.buildLane = BuildLaneTest.lane("off");

        assertEquals(3750, budget.longestRun().toSeconds());
        assertTrue(guide.contains("`runWorker.buildLane: \"off\"` 3750 is enough"));

        budget.runtime = new ArmFakeRuntime();
        budget.maxWallClockSeconds = 1;
        assertEquals(1005, budget.longestRun().toSeconds());
        assertTrue(guide.contains("never less than 1005"));
    }

    private RunAckBudget budget(RunRuntime arm) {
        RunAckBudget budget = new RunAckBudget();
        budget.runtime = arm;
        budget.signIns = WorkerSignInRuntime.select("kubernetes", WorkerRuntimesTest::unusedClient, this::clusterConfig);
        budget.resultAckSeconds = shipped.getValue("spire.run.result-ack-seconds", Long.class);
        budget.buildLane = BuildLaneTest.lane(shipped.getValue("spire.run.build-lane", String.class));
        budget.maxWallClockSeconds = shipped.getValue("spire.run.max-wall-clock-seconds", Long.class);
        budget.maxAgeMs = maxAge(RunAckBudget.WORK_CHANNEL);
        budget.pollRecords = pollRecords(RunAckBudget.WORK_CHANNEL);
        budget.queueSizeFactor = queueSizeFactor(RunAckBudget.WORK_CHANNEL);
        budget.reviewMaxAgeMs = maxAge(RunAckBudget.REVIEW_CHANNEL);
        budget.reviewPollRecords = pollRecords(RunAckBudget.REVIEW_CHANNEL);
        budget.reviewQueueSizeFactor = queueSizeFactor(RunAckBudget.REVIEW_CHANNEL);
        budget.controlMaxAgeMs = maxAge(RunAckBudget.CONTROL_CHANNEL);
        budget.controlPollRecords = pollRecords(RunAckBudget.CONTROL_CHANNEL);
        budget.controlQueueSizeFactor = queueSizeFactor(RunAckBudget.CONTROL_CHANNEL);
        budget.signInMaxAgeMs = maxAge(RunAckBudget.SIGN_IN_CHANNEL);
        budget.signInPollRecords = pollRecords(RunAckBudget.SIGN_IN_CHANNEL);
        budget.signInQueueSizeFactor = queueSizeFactor(RunAckBudget.SIGN_IN_CHANNEL);
        return budget;
    }

    /** The arm that production builds, so its own formulas for the windows count, and not numbers of a fake. */
    private RunRuntime clusterArm() {
        return WorkerRuntimesTest.with(Optional.empty()).select("kubernetes", WorkerRuntimesTest::unusedClient,
                this::clusterConfig);
    }

    private KubernetesRuntimeConfig clusterConfig() {
        KubernetesRuntimeSettings settings = KubernetesRuntimeSettingsTest.settings();
        settings.unitStartTimeout = time("unit-start-timeout");
        settings.initTimeout = time("init-timeout");
        settings.publishTimeout = time("publish-timeout").plus(morePublishTime);
        settings.seal.deadline = time("seal.deadline");
        return KubernetesRuntimeSettingsTest.config(settings);
    }

    private Duration time(String name) {
        return DurationConverter.parseDuration(shipped.getValue("spire.run.k8s." + name, String.class));
    }

    private long maxAge(String channel) {
        return shipped.getValue(INCOMING + channel + MAX_AGE, Long.class);
    }

    private int pollRecords(String channel) {
        return shipped.getValue(INCOMING + channel + ".max.poll.records", Integer.class);
    }

    private int queueSizeFactor(String channel) {
        return shipped.getValue(INCOMING + channel + ".max-queue-size-factor", Integer.class);
    }
}
