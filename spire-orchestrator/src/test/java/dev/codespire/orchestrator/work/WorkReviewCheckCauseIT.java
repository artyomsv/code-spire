package dev.codespire.orchestrator.work;

import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewCheckCauseIT extends WorkReviewChecksFixture {
    @Inject EncryptionService targetEncryption;

    @Test void encryptedBatchKeepsEachCauseWithItsNumberAfterSummaryGrouping() throws Exception {
        String id = delivered(61);
        failedShardsWithUnreadableJobs(id);
        forge.stubFor(get(urlEqualTo("/repos/" + scope + "/actions/jobs/13/logs"))
                .willReturn(ok("Could not download plugin TEST-private: connection timed out")));
        observer.advance(id);
        String prompt = dispatchedFix().execution().prompt();
        assertTrue(prompt.contains("T1 [blocking check]"));
        assertTrue(prompt.contains("T2 [blocking external check]"));
        assertFalse(prompt.contains("TEST-private"));
        assertFalse(store.history(id).toString().contains("TEST-private"));
        assertFalse(batchColumn(id, 1, "encode(targets,'escape')").contains("DEPENDENCY_TRANSFER"));
        WorkReviewFixRows.Batch batch = reviewFixes.list(id, store.load(id).generation()).getFirst();
        assertEquals(List.of(CheckCause.CODE, CheckCause.DEPENDENCY_TRANSFER),
                batch.targets().stream().map(WorkReviewFixPrompt.Target::cause).toList());
        try (Connection c = dataSource.getConnection()) {
            assertEquals(batch.targets(), reviewFixes.stored(c, batch.id(), true).targets());
        }
    }

    @Test void legacyEncryptedTargetCannotAcquireACauseFromItsMessage() throws Exception {
        String id = delivered(61);
        failedChecks(id);
        requires("TEST-unit");
        observer.advance(id);
        WorkReviewFixRows.Batch batch = reviewFixes.list(id, store.load(id).generation()).getFirst();
        String old = """
                [{"number":1,"key":"check:1","severity":"BLOCKER","location":"TEST-unit",
                  "message":"The CI runner lost its connection.","threadRef":null,"blocking":true}]
                """;
        byte[] encrypted = targetEncryption.encrypt(old.getBytes(StandardCharsets.UTF_8), "work-review-fix:" + batch.id());
        executeWith("UPDATE work_review_fix SET targets=? WHERE fix_id=?", encrypted, batch.id());
        try (Connection c = dataSource.getConnection()) {
            WorkReviewFixPrompt.Target legacy = reviewFixes.stored(c, batch.id(), true).targets().getFirst();
            assertEquals(CheckCause.UNKNOWN, legacy.cause());
            assertFalse(legacy.cause().external());
            assertTrue(legacy.blocking());
        }
    }
}
