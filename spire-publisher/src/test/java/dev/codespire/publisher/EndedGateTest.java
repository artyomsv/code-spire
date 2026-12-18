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
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code spire-publish-held --agent-ended} against a real bare origin: a checkpoint, and never a push. */
class EndedGateTest {
    private static final String BRANCH = "spire/TEST-gate";
    private static final String PUSHED = "\"event\":\"pushed\"";
    private static final String CHECKPOINT = "\"event\":\"checkpoint\"";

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
    }

    @Test
    void anEmptyHandoffOfAnyOtherBuildHasNoCheckpoint() throws Exception {
        assertEquals(0, gate(git.handoff, PublicationPolicy.held(), List.of()), lines());

        assertFalse(lines().contains(CHECKPOINT), lines());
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
        PublisherConfig config = new PublisherConfig(git.originUri(), "main", git.base, BRANCH, protectedPaths,
                10_000_000L, null, handoff, null);
        return PublisherMain.gateEnded(config, policy,
                new OutcomeWriter(new PrintStream(output, true, StandardCharsets.UTF_8)));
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
