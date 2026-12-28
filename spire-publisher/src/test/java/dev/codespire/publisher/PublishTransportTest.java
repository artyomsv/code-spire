package dev.codespire.publisher;

import dev.codespire.workspace.PublishRepo;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PublishTransportTest {
    @AfterEach
    void release() {
        PublishRepo.releaseAllPackWindows();
    }

    @Test
    void aFailedLeaseReadCannotPushOrExposeTheRemote(@TempDir Path dir) throws Exception {
        PublishCycleTest fixture = new PublishCycleTest();
        Path origin = fixture.origin(dir);
        String base = fixture.rev(origin, "HEAD");
        Path bundle = fixture.agentBundle(dir, origin, base, "echo TEST > repair.txt");
        String tip = fixture.rev(dir.resolve("agent-ws"), "HEAD");
        Path remote = Files.move(origin, dir.resolve("TEST-secret.git"));
        try (PublishRepo repo = PublishRepo.cloneBranch(remote.toUri().toString(), "main", dir.resolve("clone"), null)) {
            Files.move(remote, origin);
            GitAPIException failure = assertThrows(GitAPIException.class, () -> repo.remoteHead("main", null));
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("TEST-secret"));
            PublishCycle cycle = fixture.landFix(repo, base, tip, null);
            assertFalse(cycle.handle(bundle));
            assertFalse(cycle.finish());
        }
        assertTrue(fixture.written().contains("PUSH_TRANSPORT_FAILED"), fixture.written());
        assertFalse(fixture.written().contains("TEST-secret"));
        assertFalse(fixture.written().contains("PERMITTED_HEAD_UNAVAILABLE"));
        assertFalse(fixture.written().contains("PUSH_REJECTED"));
    }
}
