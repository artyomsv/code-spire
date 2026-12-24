package dev.codespire.orchestrator.work;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.worksource.WorkSourceType;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

/** Only GitHub's requests are counted, so only its limit has a bell row of its own (artyomsv/code-spire#638). */
@QuarkusTest
class WorkSourceLimitAttentionTest extends WorkFixture {
    private List<String> messages() throws Exception {
        String name = sources.get(source).orElseThrow().name();
        List<AttentionView> rows = new ArrayList<>();
        try (Connection c = dataSource.getConnection()) { WorkAttentionRows.collect(c, rows); }
        return rows.stream().filter(row -> name.equals(row.subject())).map(AttentionView::message).toList();
    }

    private void limited(WorkSourceType type) throws Exception {
        executeWith("UPDATE work_source SET type=?,health='tracker_rate_limited' WHERE id=?", type.name(), source);
    }

    @Test
    void aLimitedGitHubSourceIsLeftToTheRowOfItsAccount() throws Exception {
        limited(WorkSourceType.GITHUB);
        assertEquals(List.of(), messages());
    }

    @ParameterizedTest
    @EnumSource(value = WorkSourceType.class, names = "GITHUB", mode = EnumSource.Mode.EXCLUDE)
    void aLimitedSourceThatNobodyCountsSaysThatItGoesOnByItself(WorkSourceType type) throws Exception {
        limited(type);
        assertEquals(List.of("The tracker limits the requests of this account. The scan goes on by itself when the limit ends."), messages());
    }

    /** The end of a limit does not help an account that is switched off. */
    @Test
    void aLimitedSourceWhoseAccountIsOffNeedsAPerson() throws Exception {
        limited(WorkSourceType.JIRA);
        execute("UPDATE scm_provider SET enabled=false WHERE id=?", account);
        assertEquals(List.of("The tracker or its serving account needs attention before work can continue."), messages());
    }
}
