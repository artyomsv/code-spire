package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import java.sql.*;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

abstract class WorkContinuedLandFixture extends WorkLandFixture {
    String latestEffect(String id,String column) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(
                "SELECT "+column+" FROM work_land_effect WHERE work_item_id=? ORDER BY created_at DESC LIMIT 1")) {
            ps.setString(1,id);try(ResultSet rs=ps.executeQuery()){assertTrue(rs.next(),"no land effect");return rs.getString(1);}
        }
    }
    void stubBranch(String name, String sha) {
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/" + ("main".equals(name) ? "main" : ".+")))
                .willReturn(okJson(mapper.createObjectNode().put("name", name)
                        .set("commit", mapper.createObjectNode().put("sha", sha)).toString())));
    }
    void tip(String id, String head) {
        String branch = store.load(id).control().branch();
        stubBranch(branch, head);
        stubBranch("main", BASE_NOW);
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(
                pullJson("open", false, head, "clean", null).replace("TEST-head", branch))));
        checks(head, "success");
    }

    int branchReads() {
        return forge.countRequestsMatching(getRequestedFor(urlPathMatching("/repos/" + scope + "/branches/.+")).build()).getCount();
    }

    /** A person took the item over at {@code head}, and an operator continues it there. */
    void takenOverAndContinued(String id, String head) {
        control.suspend(id, "scm", "TEST-takeover", "900123", head);
        tip(id, head);
        WorkResumePreview.Preview preview = previews.preview(id);
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                preview.revision(), preview.binding(), "TEST-continue");
        WorkItemTransitions.Outcome continued = control.resume(id, "TEST-admin", request);
        assertEquals(200, continued.status(), continued.reason());
    }

    WorkItemEvent continueLand(String id, String head) {
        WorkItemEvent before = store.load(id);
        assertEquals("land", before.phase());
        control.suspend(id, "scm", "TEST-land-takeover", "900123", head);
        tip(id, head);
        var preview = previews.preview(id);
        var option = preview.choices().getFirst();
        assertTrue(option.isAvailable(), option.refusals().toString());
        assertEquals(new ResumeBudget.Cost(0, 0, false), option.builds());
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                preview.revision(), preview.binding(), "TEST-continue land");
        var result = control.resume(id, "TEST-admin", request);
        assertEquals(200, result.status(), result.reason());
        var history = store.history(id);
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        assertEquals(history, store.history(id));
        var after = store.load(id);
        assertEquals(before.generation(), after.generation());
        assertEquals(before.preparation(), after.preparation());
        assertEquals(before.steps(), after.steps());
        assertEquals(before.progress().runs(), after.progress().runs());
        assertEquals(before.progress().execution().pullRequest(), after.progress().execution().pullRequest());
        assertEquals(head, after.progress().execution().head());
        land.drain();
        assertEquals(0, merges());
        return after;
    }

    void resumeFix(String id, String head, RunCommand.ExecuteWorkRun interrupted) throws Exception {
        WorkItemEvent before = store.load(id);
        control.suspend(id, "scm", "TEST-takeover", "900123", head);
        tip(id, head);
        assertEquals(409, transitions.resume(id, store.history(id).size(), true).status());
        WorkResumePreview.Preview preview = previews.preview(id);
        ResumeOptions.Option option = preview.choices().getFirst();
        assertTrue(option.isAvailable(), option.refusals().toString());
        assertEquals(new ResumeBudget.Cost(1, 1, false), option.builds());
        assertEquals(head, option.startHead());
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                preview.revision(), preview.binding(), "TEST-retry fix");
        WorkItemTransitions.Outcome result = control.resume(id, "TEST-admin", request);
        assertEquals(200, result.status(), result.reason());
        assertEquals(409, control.resume(id, "TEST-admin", request).status());
        WorkItemEvent queued = store.load(id);
        assertEquals(before.generation(), queued.generation());
        assertEquals(before.steps(), queued.steps());
        assertEquals(before.progress().execution(), queued.progress().execution());
        assertEquals(before.progress().runs(), queued.progress().runs());
        assertEquals(before.progress().repairs() + 1, queued.progress().repairs());
        assertEquals(head, queued.control().observedHead());
        assertTrue(fixOwners.fixing(review));
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='pending'", id));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?", interrupted.runId()));
        obsoleteFix(interrupted, queued);
    }

    private void obsoleteFix(RunCommand.ExecuteWorkRun interrupted, WorkItemEvent queued) {
        RunResult.RunWorkReady obsolete = new RunResult.RunWorkReady(interrupted.runId(), interrupted.work(),
                "8".repeat(40), List.of("TEST-old"), Map.of("INPUT", 7L), 9);
        saga.on(obsolete);
        saga.on(obsolete);
        WorkItemEvent latest = store.load(queued.workItemId());
        assertEquals(queued.progress().attemptId(), latest.progress().attemptId());
        assertEquals(queued.progress().wallSeconds() + 9, latest.progress().wallSeconds());
        assertEquals(queued.progress().runs(), latest.progress().runs());
        assertEquals(queued.progress().repairs(), latest.progress().repairs());
    }
}
