package dev.codespire.publisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.workspace.PublishRepo;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A publisher whose agent has ended, against a real bare origin: {@code --agent-ended} without DONE, or beside it with DONE. */
class EndedHandoffTest {

    private static final String BRANCH = "spire/TEST";

    private static final String PUSHED = "\"event\":\"pushed\"";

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
    void theLastCheckpointIsPushedOnceWithoutDone() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        git.commitAndBundle("two.txt", "TEST two");
        git.commitAndBundle("three.txt", "TEST three");

        assertEquals(0, publish(git.handoff, List.of()), lines());

        assertEquals(git.agentHead(), remoteHead());
        assertEquals(1, lines().split(PUSHED, -1).length - 1, lines());
    }

    /** The last tree equals one the gate allows; only the checkpoint between shows the protected file. */
    @Test
    void aProtectedFileAddedAndRemovedAgainIsRefusedAndNothingIsPushed() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        git.commitAndBundle("guarded.txt", "TEST protected");
        git.run(git.agent, "git", "rm", "-q", "guarded.txt");
        git.commitAndBundle("three.txt", "TEST three");

        assertEquals(1, publish(git.handoff, List.of("guarded.txt")), lines());

        assertEquals("", remoteHead());
        assertTrue(lines().contains("gate_refused"), lines());
        assertFalse(lines().contains(PUSHED), lines());
    }

    @Test
    void anUnreadableLastBundleIsReportedAndTheOneBeforeItIsPushed() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");
        Files.writeString(git.handoff.resolve("2.bundle"), "TEST not a bundle");

        assertEquals(0, publish(git.handoff, List.of()), lines());

        assertEquals(git.agentHead(), remoteHead());
        assertTrue(lines().indexOf("BUNDLE_UNREADABLE") < lines().indexOf(PUSHED), lines());
        assertTrue(lines().contains("BUNDLE_UNREADABLE"), lines());
    }

    @Test
    void anEmptyHandoffIsSaidAndIsNoFailure() throws Exception {
        assertEquals(0, publish(git.handoff, List.of()), lines());

        assertEquals("{\"event\":\"nothing_to_publish\"}", lines().trim());
        assertEquals("", remoteHead());
    }

    /** A publisher beside its agent says it too: a failed run can then say that nothing was pushed. */
    @Test
    void aPublisherBesideAnAgentThatLeftNothingSaysSo() throws Exception {
        assertEquals(0, publishBesideAnEndedAgent(), lines());

        assertEquals("{\"event\":\"nothing_to_publish\"}", lines().trim());
    }

    @Test
    void aPublisherBesideAnAgentThatPushedDoesNotSayThatThereWasNothing() throws Exception {
        git.commitAndBundle("one.txt", "TEST one");

        assertEquals(0, publishBesideAnEndedAgent(), lines());

        assertTrue(lines().contains(PUSHED), lines());
        assertFalse(lines().contains("nothing_to_publish"), lines());
    }

    private int publishBesideAnEndedAgent() throws Exception {
        Files.writeString(git.handoff.resolve(PublisherMain.DONE_SENTINEL), "");
        PublisherConfig config = new PublisherConfig(git.originUri(), "main", git.base, BRANCH, List.of(),
                10_000_000L, null, git.handoff, null);
        return PublisherMain.publish(config, PublicationPolicy.automatic(),
                new OutcomeWriter(new PrintStream(output, true, StandardCharsets.UTF_8)));
    }

    @Test
    void aHandoffThatIsNotMountedIsAFailureAndNotAnEmptyOne() throws Exception {
        assertEquals(1, publish(dir.resolve("TEST-not-mounted"), List.of()), lines());

        assertTrue(lines().contains("PUBLISHER_FAILED"), lines());
        assertFalse(lines().contains("nothing_to_publish"), lines());
    }

    private int publish(Path handoff, List<String> protectedPaths) {
        PublisherConfig config = new PublisherConfig(git.originUri(), "main", git.base, BRANCH, protectedPaths,
                10_000_000L, null, handoff, null);
        return PublisherMain.publishEnded(config,
                new OutcomeWriter(new PrintStream(output, true, StandardCharsets.UTF_8)));
    }

    private String remoteHead() throws Exception {
        return git.out(git.bare, "git", "for-each-ref", "--format=%(objectname)", "refs/heads/" + BRANCH);
    }

    private String lines() {
        return output.toString(StandardCharsets.UTF_8);
    }
}
