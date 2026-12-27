package dev.codespire.publisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.workspace.PublishRepo;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code spire-publish-held --agent-ended} against a real bare origin: a checkpoint, and never a push. */
class EndedGateTest {
    private static final String BRANCH = "spire/TEST-gate";
    private static final String PUSHED = "\"event\":\"pushed\"";
    private static final String CHECKPOINT = "\"event\":\"checkpoint\"";
    private static final String NOTHING = "nothing_to_publish";

    @TempDir
    Path dir;

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private GitFixture git;

    @BeforeEach
    void origin() throws Exception {
        git = new GitFixture(dir);
    }

    @AfterEach
    void release() {
        PublishRepo.releaseAllPackWindows();
    }

    @Test
    void theLastBundleIsTheCheckpointWithoutDoneAndNothingIsPushed() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        git.commitAndBundle("two.txt", "TEST two");

        assertEquals(0, gate(git.handoff, PublicationPolicy.held(), List.of()), lines());

        assertEquals(git.agentHead(), lastCheckpointHead());
        assertFalse(lines().contains(PUSHED), lines());
        assertEquals("", remoteHead());
    }

    /** For the uploader that runs later, which has no clone to find it out with. */
    @Test
    void aBuildForTheStoreAlsoNamesTheBundleThatIsEnough() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        git.commitAndBundle("two.txt", "TEST two");

        assertEquals(0, gateBesideAnAgent(), lines());

        assertTrue(lines().contains(named(git.handoff.resolve("2.bundle"))), lines());
    }

    /** Its first bundle is whole; the newer one still names the head, and git does not read it, because it has it. */
    @Test
    void aCutBundleWithTheSameHeadIsNotTheOneThatIsNamed() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        Path first = git.handoff.resolve("1.bundle");
        byte[] whole = Files.readAllBytes(first);
        Files.write(git.handoff.resolve("2.bundle"), Arrays.copyOf(whole, whole.length - 30));

        assertEquals(0, gateBesideAnAgent(), lines());

        assertTrue(lines().contains(named(first)), lines());
    }

    /** The build is as good as before: only the store does not get it. */
    @Test
    void aBuildThatCannotBeProvedKeepsItsCheckpoint() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        PublisherConfig config = config(git.handoff, List.of());
        try (PublishRepo clone = PublishRepo.cloneBranch(git.originUri(), "main", dir.resolve("clone"), null);
             StoreBundle bundle = StoreBundle.of(config, PublicationPolicy.held().forAStore(), clone)) {
            bundle.report("c".repeat(40), outcome());
            bundle.report(git.agentHead(), StoreBudget.of(Duration.ZERO, () -> 0), outcome());
        }

        assertEquals("{\"event\":\"store_failed\",\"cause\":\"bundle_not_proved\"}\n"
                + "{\"event\":\"store_failed\",\"cause\":\"no_time\"}", lines().strip().replace("\r", ""));
    }

    /** It got no link, so it can send nothing, and nothing reads this handoff later to send it. */
    @Test
    void aGateAfterTheAgentThatGotNoLinkProvesNothing() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");

        assertEquals(0, gate(git.handoff, PublicationPolicy.held().forAStore(), List.of()), lines());

        assertEquals(git.agentHead(), lastCheckpointHead());
        assertFalse(lines().contains("store"), lines());
    }

    /** As on an arm that gates beside the agent. */
    private int gateBesideAnAgent() throws Exception {
        Files.writeString(git.handoff.resolve(PublisherMain.DONE_SENTINEL), "");
        return PublisherMain.publish(config(git.handoff, List.of()), PublicationPolicy.held().forAStore(), outcome());
    }

    @Test
    void aBuildForTheDiskNamesNoBundle() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");

        assertEquals(0, gate(git.handoff, PublicationPolicy.held(), List.of()), lines());

        assertFalse(lines().contains("store"), lines());
    }

    @Test
    void theGateBesideAnAgentNamesNoBundleForTheDisk() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        Files.writeString(git.handoff.resolve(PublisherMain.DONE_SENTINEL), "");

        assertEquals(0, PublisherMain.publish(config(git.handoff, List.of()), PublicationPolicy.held(), outcome()), lines());

        assertFalse(lines().contains("store"), lines());
    }

    @Test
    void anEmptyBuildNamesNoBundle() throws Exception {
        assertEquals(0, gate(git.handoff, PublicationPolicy.held().allowingEmpty().forAStore(), List.of()), lines());

        assertFalse(lines().contains("store"), lines());
    }

    private String named(Path bundle) throws Exception {
        return "{\"event\":\"store_bundle\",\"head\":\"" + git.agentHead() + "\",\"sha256\":\""
                + StoredHandoffCase.digestOf(bundle) + "\"}";
    }

    @Test
    void doneChangesNothing() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        Files.writeString(git.handoff.resolve(PublisherMain.DONE_SENTINEL), "");

        assertEquals(0, gate(git.handoff, PublicationPolicy.held(), List.of()), lines());

        assertEquals(git.agentHead(), lastCheckpointHead());
        assertEquals("", remoteHead());
    }

    @Test
    void aProtectedPathInALaterBundleIsRefused() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        git.commitAndBundle("guarded.txt", "TEST protected");

        assertEquals(1, gate(git.handoff, PublicationPolicy.held(), List.of("guarded.txt")), lines());

        assertTrue(lines().contains("gate_refused"), lines());
        assertFalse(lines().contains(PUSHED), lines());
        assertEquals("", remoteHead());
    }

    @Test
    void anEmptyHandoffOfAStepThatMayBeEmptyIsAnEmptyCheckpoint() throws Exception {
        assertEquals(0, gate(git.handoff, PublicationPolicy.held().allowingEmpty(), List.of()), lines());

        assertTrue(lines().contains(CHECKPOINT + ",\"head\":\"" + git.base + "\""), lines());
        assertTrue(lines().contains("\"empty\":true"), lines());
        assertFalse(lines().contains(NOTHING), "it has its answer: " + lines());
    }

    /** It says so: the run worker takes silence for a log that was lost, and would make a second gate. */
    @Test
    void anEmptyHandoffOfAnyOtherBuildHasNoCheckpoint() throws Exception {
        assertEquals(0, gate(git.handoff, PublicationPolicy.held(), List.of()), lines());

        assertEquals("{\"event\":\"nothing_to_publish\"}", lines().strip());
    }

    @Test
    void aGateWithACheckpointDoesNotSayThatThereIsNothing() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");

        assertEquals(0, gate(git.handoff, PublicationPolicy.held(), List.of()), lines());

        assertFalse(lines().contains(NOTHING), lines());
    }

    /** The checkpoint lines of a large build can fill the log, and then only its end is read. */
    @Test
    void theStepSummaryIsThereAgainAfterTheLastCheckpoint() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        git.commitAndBundle("two.txt", "TEST two");
        Files.writeString(git.handoff.resolve(HandoffFiles.STEP_SUMMARY), "{\"decisions\":[\"TEST decision\"]}");

        assertEquals(0, gate(git.handoff, PublicationPolicy.held(), List.of()), lines());

        List<String> all = lines().lines().toList();
        assertEquals(4, all.size(), lines());
        assertTrue(all.getFirst().contains("TEST decision"), lines());
        assertTrue(all.get(1).contains(CHECKPOINT) && all.get(2).contains(CHECKPOINT), lines());
        assertEquals(all.getFirst(), all.getLast());
    }

    @Test
    void aHandoffThatIsNotMountedIsAFailureAndNotAnEmptyBuild() throws Exception {
        assertEquals(1, gate(dir.resolve("TEST-not-mounted"), PublicationPolicy.held().allowingEmpty(), List.of()),
                lines());

        assertTrue(lines().contains("PUBLISHER_FAILED"), lines());
        assertFalse(lines().contains(CHECKPOINT), lines());
    }

    /** The automatic policy pushes whatever it handles, so the gate refuses to run with it. */
    @Test
    void onlyAHeldPolicyIsGated() {
        assertThrows(IllegalArgumentException.class,
                () -> gate(git.handoff, PublicationPolicy.automatic(), List.of()));
    }

    private int gate(Path handoff, PublicationPolicy policy, List<String> protectedPaths) {
        return PublisherMain.gateEnded(new PublisherMain.Gated(config(handoff, protectedPaths), policy,
                GateUpload.startedNow(Map.of())), outcome());
    }

    private PublisherConfig config(Path handoff, List<String> protectedPaths) {
        return new PublisherConfig(git.originUri(), "main", git.base, BRANCH, protectedPaths, 10_000_000L, null, handoff, null);
    }

    private OutcomeWriter outcome() {
        return new OutcomeWriter(new PrintStream(output, true, StandardCharsets.UTF_8));
    }

    private String lastCheckpointHead() {
        String last = lines().lines().filter(line -> line.contains(CHECKPOINT)).reduce((first, second) -> second)
                .orElseThrow(() -> new AssertionError("no checkpoint in: " + lines()));
        int start = last.indexOf("\"head\":\"") + 8;
        return last.substring(start, start + 40);
    }

    private String remoteHead() throws Exception {
        return git.out(git.bare, "git", "for-each-ref", "--format=%(objectname)", "refs/heads/" + BRANCH);
    }

    private String lines() {
        return output.toString(StandardCharsets.UTF_8);
    }
}
