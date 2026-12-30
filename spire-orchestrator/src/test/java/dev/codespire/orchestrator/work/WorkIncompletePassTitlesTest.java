package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.junit.jupiter.api.Assertions.assertNull;

@QuarkusTest
@TestSecurity(user = "TEST-title-viewer", roles = "spire-viewer")
class WorkIncompletePassTitlesTest extends WorkTitleRecheckFixture {
    @Inject WorkTitleRecheck accessChecks;

    @Test
    void incompletePassStillRechecksAccessAfterTheLastWatermark() throws Exception {
        discoverIdle();
        lists(mapper.createArrayNode());
        answer(path, aResponse().withStatus(404));
        execute("UPDATE work_source SET scan_watermark=now()-interval '1 day',scan_incomplete=true,"
                + "scan_pass_started_at=now(),scan_pass_basis='test' WHERE id=?", source);
        try (Connection c = dataSource.getConnection()) {
            WorkScanPass.finish(c, source, "test");
        }
        accessChecks.afterScan(source);
        assertNull(title());
    }
}
