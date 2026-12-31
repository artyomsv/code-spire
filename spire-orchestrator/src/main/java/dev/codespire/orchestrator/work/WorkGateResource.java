package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.ResolveGate;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.orchestrator.security.OidcSubjects;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

@Path("/api/approvals")
@RolesAllowed({"spire-viewer","spire-admin"})
@Produces(MediaType.APPLICATION_JSON) @Consumes(MediaType.APPLICATION_JSON)
public class WorkGateResource {
    @Inject WorkItemTransitions transitions;
    @Inject WorkGatePreview previews;
    @Inject WorkGateAnswers answers;
    @Inject DataSource dataSource;
    @Inject SecurityIdentity identity;
    @Inject WorkGateChannels channels;
    @Inject WorkItemStore store;
    @Inject WorkDraftTransitions drafts;
    @Inject WorkRefusalAnswers refusals;
    @Inject WorkVerifyAcceptances acceptances;
    public record View(String workItemId,String issueKey,WorkGate gate,boolean prReviewAvailable,String prReviewDetail,String trackerCommand, Freshness freshness) {
        public View(String workItemId, String issueKey, WorkGate gate, boolean prReviewAvailable,
                    String prReviewDetail, String trackerCommand) {
            this(workItemId, issueKey, gate, prReviewAvailable, prReviewDetail, trackerCommand, null);
        }
    }
    public record Freshness(UUID gateId, long version, List<String> changes, boolean incomplete) {}
    public record Answer(long expectedVersion, String idempotencyKey, JsonNode approve, String note) {
        public Answer(long expectedVersion, String idempotencyKey, boolean approve, String note) {
            this(expectedVersion, idempotencyKey, BooleanNode.valueOf(approve), note);
        }
    }
    public record Revision(long expectedVersion,String idempotencyKey,String note) {}
    public record Acceptance(long expectedVersion,String idempotencyKey,String note) {}

    /**
     * @param item one work item's decisions only. The list stops at 100, so a decision panel asks for its own item:
     *     a row missing from the whole list proves nothing.
     */
    @GET public List<View> list(@QueryParam("history") @DefaultValue("false") boolean history,@QueryParam("item") String item) {
        String sql=history?"SELECT g.id,g.work_item_id,w.issue_key FROM work_item_gate g JOIN work_item w ON w.id=g.work_item_id WHERE g.state<>'OPEN' AND (CAST(? AS text) IS NULL OR g.work_item_id=?) ORDER BY g.opened_at DESC,g.id LIMIT 100"
                :"SELECT g.id,g.work_item_id,w.issue_key FROM work_item_gate g JOIN work_item w ON w.id=g.work_item_id WHERE g.state='OPEN' AND (CAST(? AS text) IS NULL OR g.work_item_id=?) ORDER BY g.expires_at,g.id LIMIT 100";
        Preview mode = !history && item != null ? Preview.SCOPED : Preview.NONE;
        List<Row> rows = new ArrayList<>();
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(sql)) {
            ps.setString(1,item);ps.setString(2,item);
            try(ResultSet rs=ps.executeQuery()) {
                while(rs.next())rows.add(new Row(rs.getString(2),rs.getString(3),rs.getObject(1,UUID.class)));
            }
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        // Release the list connection before a scoped preview asks the tracker.
        return rows.stream().map(row -> view(row, mode)).toList();
    }
    public record RefusalAnswer(long expectedVersion, long generation, UUID attemptId, String idempotencyKey, String note) {}

    @POST @Path("/{id}/stop-refusal") @RolesAllowed("spire-admin")
    public Response stopRefusal(@PathParam("id") UUID id, RefusalAnswer input) {
        return resolveRefusal(id, input, WorkRefusalAnswers.Action.STOP);
    }

    @POST @Path("/{id}/retry-refusal") @RolesAllowed("spire-admin")
    public Response retryRefusal(@PathParam("id") UUID id, RefusalAnswer input) {
        return resolveRefusal(id, input, WorkRefusalAnswers.Action.RETRY);
    }

    @POST @Path("/{id}/deliver-refusal") @RolesAllowed("spire-admin")
    public Response deliverRefusal(@PathParam("id") UUID id, RefusalAnswer input) {
        return resolveRefusal(id, input, WorkRefusalAnswers.Action.DELIVER);
    }

    private Response resolveRefusal(UUID id, RefusalAnswer input, WorkRefusalAnswers.Action action) {
        if (input == null || input.expectedVersion() < 1 || input.generation() < 1 || input.attemptId() == null
                || input.idempotencyKey() == null || input.idempotencyKey().isBlank())
            throw new BadRequestException("A gate version, generation, attempt and answer identity are required");
        String subject = OidcSubjects.of(identity);
        if (subject.isBlank()) throw new ForbiddenException("A verified operator identity is required");
        var answer = new WorkRefusalAnswers.Resolution(id, input.expectedVersion(), input.generation(),
                input.attemptId(), input.idempotencyKey(), subject, input.note());
        var result = refusals.resolve(answer, action);
        return Response.status(result.status()).entity(result.body()).build();
    }


    private record Row(String itemId, String issueKey, UUID gateId) {}
    private enum Preview { SCOPED, NONE }

    private View view(Row row, Preview mode) {
        String itemId = row.itemId();
        List<EventEnvelope> history = store.history(itemId);
        WorkGate gate = WorkGateHistory.read(history, row.gateId());
        boolean explicit = "land".equals(gate.phase()) && gate.itemRevision() > 0 && gate.itemRevision() <= history.size()
                && WorkContinuedLand.isExplicitAnswerRequired(history.subList(0, (int) gate.itemRevision()));
        boolean available = !explicit && "land".equals(gate.phase()) && channels.approvalAvailable(store.load(itemId).repositoryId());
        return new View(itemId,row.issueKey(),gate,available,
                explicit ? "Approve this new land decision on the dashboard or with its tracker command after review and checks pass." :
                available?"A current human approval of the linked PR head may answer this land gate.":"PR review answers are unavailable for this forge or phase; use dashboard or tracker.",
                gate.refusal()!=null?null:WorkGateCommand.line(gate,dev.codespire.worksource.SlashCommand.APPROVE),
                mode == Preview.SCOPED && "OPEN".equals(gate.state()) ? previews.read(history, gate) : null);
    }
    @POST @Path("/{id}/refresh-land") @RolesAllowed("spire-admin")
    public Response refreshLand(@PathParam("id") UUID id, Revision input) {
        if (input == null || input.expectedVersion() < 1 || input.idempotencyKey() == null || input.idempotencyKey().isBlank())
            throw new BadRequestException("A version and request identity are required");
        String subject = OidcSubjects.of(identity);
        if (subject.isBlank()) throw new ForbiddenException("A verified operator identity is required");
        WorkGate gate = transitions.gateFromHistory(transitions.gateItem(id), id);
        if (!WorkGateEvidence.canRefresh(gate))
            return Response.status(409).entity(Map.of("reason", "gate_changed")).build();
        ResolveGate command = new ResolveGate(id, input.expectedVersion(), input.idempotencyKey(), true,
                input.note(), subject, ResolveGate.Channel.DASHBOARD, gate.generation(), gate.artifact());
        WorkItemTransitions.Outcome result = answers.refreshLand(command);
        return Response.status(result.status()).entity(result.body()).build();
    }

    @POST @Path("/{id}/answer") @RolesAllowed("spire-admin")
    public Response answer(@PathParam("id") UUID id,Answer input) {
        if(input==null || input.expectedVersion()<1 || input.idempotencyKey()==null || input.idempotencyKey().isBlank())throw new BadRequestException("A version and answer identity are required");
        String subject=OidcSubjects.of(identity);
        if(subject.isBlank())throw new ForbiddenException("A verified operator identity is required");
        if (input.approve() == null || !input.approve().isBoolean())
            throw new BadRequestException("An explicit approval or rejection is required");
        var result=transitions.answer(id,input.expectedVersion(),input.idempotencyKey(),input.approve().booleanValue(),input.note(),subject);
        return Response.status(result.status()).entity(result.body()).build();
    }
    /**
     * Accept unverified (ADR-046, amended 2026-12-20): the checks of this build did not run, and the operator lets it
     * go on as it is, with a note that says why. Dashboard only; a tracker command carries no note, so it cannot accept.
     */
    @POST @Path("/{id}/accept-unverified") @RolesAllowed("spire-admin")
    public Response acceptUnverified(@PathParam("id") UUID id,Acceptance input) {
        if(input==null || input.expectedVersion()<1 || input.idempotencyKey()==null || input.idempotencyKey().isBlank()
                || input.note()==null || input.note().isBlank())throw new BadRequestException("A version, an answer identity and a note are required");
        String note=input.note().strip();
        if(note.length()>dev.codespire.contract.work.WorkAcceptance.MAX_NOTE_CHARS)
            throw new BadRequestException("The note has at most "+dev.codespire.contract.work.WorkAcceptance.MAX_NOTE_CHARS+" characters");
        String subject=OidcSubjects.of(identity);
        if(subject.isBlank())throw new ForbiddenException("A verified operator identity is required");
        WorkItemTransitions.Outcome result=acceptances.acceptUnverified(new WorkVerifyAcceptances.AcceptUnverified(id,input.expectedVersion(),input.idempotencyKey(),note,subject));
        return Response.status(result.status()).entity(result.body()).build();
    }
    /**
     * Revise with a note (M4 slice 3, A6, decision 8): a generated item's specification or plan result gate is sent back
     * to its run with the note. Dashboard only; a tracker command or a pull request review answers approve or reject.
     */
    @POST @Path("/{id}/revise") @RolesAllowed("spire-admin")
    public Response revise(@PathParam("id") UUID id,Revision input) {
        if(input==null || input.expectedVersion()<1 || input.idempotencyKey()==null || input.idempotencyKey().isBlank()
                || input.note()==null || input.note().isBlank())throw new BadRequestException("A version, an answer identity and a note are required");
        String subject=OidcSubjects.of(identity);
        if(subject.isBlank())throw new ForbiddenException("A verified operator identity is required");
        var result=drafts.revise(new WorkDraftTransitions.Revise(id,input.expectedVersion(),input.idempotencyKey(),input.note(),subject));
        return Response.status(result.status()).entity(result.body()).build();
    }
}
