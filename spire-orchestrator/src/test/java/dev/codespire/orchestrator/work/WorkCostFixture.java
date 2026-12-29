package dev.codespire.orchestrator.work;

import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;

/** Persist completed runs directly so the reads cannot rely on a new workflow event or dispatch. */
abstract class WorkCostFixture extends WorkFixture {
    private final String prefix = "TEST-" + UUID.randomUUID() + "-";

    String finished(String owner, String kind, int attempt) throws SQLException {
        String run = prefix + UUID.randomUUID();
        executeWith("""
                INSERT INTO factory_run(run_id,work_item_id,kind,provider_type,workspace,slug,
                    subject,attempt,status,harness,model,base_branch,base_commit,branch,started_at,ended_at)
                VALUES (?,?,?,'GITHUB','TEST','TEST','TEST',?,'succeeded','TEST','TEST','main',repeat('a',40),
                    'TEST',now() - interval '1 hour' + ? * interval '1 minute',now())
                """, run, owner, kind, attempt, attempt);
        return run;
    }

    /** Links the run to an attempt as the dispatchers do: they write the attempt's id, and no generation on the run. */
    void inGeneration(String run, long generation) throws SQLException {
        UUID attempt = UUID.randomUUID();
        executeWith("""
                INSERT INTO work_phase_attempt(id,work_item_id,generation,phase,state,started_at)
                SELECT ?,work_item_id,?,'build','completed',started_at FROM factory_run WHERE run_id=?
                """, attempt, generation, run);
        executeWith("UPDATE factory_run SET work_phase_attempt_id=? WHERE run_id=?", attempt, run);
    }

    record Dimension(String call, String token) {}
    private record Charge(String subject, String run, Dimension dimension, String payer, Long real, Long listed) {}

    UUID seat(String run, Dimension dimension, Long listed) throws SQLException {
        return line(new Charge("RUN", run, dimension, "SUBSCRIPTION", 0L, listed));
    }

    void api(String run, Dimension dimension, Long real) throws SQLException {
        line(new Charge("RUN", run, dimension, null, real, null));
    }

    void review(String run) throws SQLException {
        line(new Charge("REVIEW", run, new Dimension(run + "|slot|REVIEW", "INPUT"), "SUBSCRIPTION", 0L, 200L));
    }

    private UUID line(Charge charge) throws SQLException {
        UUID id = UUID.randomUUID();
        Long real = charge.real();
        String call = charge.dimension().call();
        if ("RUN".equals(charge.subject())) call = prefix + call;
        executeWith("""
                INSERT INTO llm_charge(id,subject_kind,subject_id,call_ref,kind,model,pricing_mode,token_type,
                    tokens,rate_millicents_per_million,cost_millicents,paid_by,list_cost_millicents)
                VALUES (?,?,?,?,'BUILD','TEST',?,?,1000000,?,?,?,?)
                """, id, charge.subject(), charge.run(), call,
                real == null ? "UNKNOWN" : "METERED", charge.dimension().token(),
                real, real, charge.payer(), charge.listed());
        return id;
    }

    @AfterEach
    void removeDetachedRunsAndReviewLines() throws SQLException {
        executeWith("DELETE FROM llm_charge WHERE call_ref LIKE ?", prefix + "%");
        executeWith("DELETE FROM factory_run WHERE run_id LIKE ?", prefix + "%");
    }
}
