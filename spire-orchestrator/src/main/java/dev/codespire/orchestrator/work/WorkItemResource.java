package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.orchestrator.web.PageParams;
import dev.codespire.worksource.*;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;

@Path("/api/work-items")
@RolesAllowed({"spire-viewer", "spire-admin"})
@Produces(MediaType.APPLICATION_JSON)
public class WorkItemResource {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkRefusalAnswers refusals;
    @Inject WorkSourceRegistry sources;
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemControl control;
    @Inject WorkDraftTransitions drafts;
    @Inject WorkReviewFixes reviewFixes;
    @Inject io.quarkus.security.identity.SecurityIdentity identity;
    /** @param regenerate with {@code readmit}: write a generated item's specification and plan again (A7); ignored without it */
    public record Resume(long expectedRevision,boolean readmit,String note,boolean regenerate) {
        public Resume(long expectedRevision,boolean readmit,String note) {this(expectedRevision,readmit,note,false);}
        public Resume(long expectedRevision,boolean readmit) {this(expectedRevision,readmit,null,false);}
    }
    @POST @Path("/{id}/resume") @RolesAllowed("spire-admin")
    @Consumes(MediaType.APPLICATION_JSON)
    public jakarta.ws.rs.core.Response resume(@PathParam("id") String id,Resume input) {
        if(input==null || input.expectedRevision()<1)throw new BadRequestException("The current work-item revision is required");
        String subject=dev.codespire.orchestrator.security.OidcSubjects.of(identity);
        if(subject.isBlank())throw new ForbiddenException("A verified operator identity is required");
        var item=store.load(id);
        // Regenerate is a readmission: its refusals, a suspended item's included, are readmission's own.
        var result=input.readmit() && input.regenerate()?drafts.regenerate(id,input.expectedRevision())
                :item!=null && "suspended".equals(item.workflowStatus())
                ?control.resume(id,input.expectedRevision(),subject,input.note())
                :transitions.resume(id,input.expectedRevision(),input.readmit());
        return jakarta.ws.rs.core.Response.status(result.status()).entity(result.body()).build();
    }
    /** Retry land and Stop on an item land handed to the operator (spec §7.6): both audited, so both need a note. */
    public record LandCommand(long expectedRevision,String note) {}
    @POST @Path("/{id}/retry-land") @RolesAllowed("spire-admin")
    @Consumes(MediaType.APPLICATION_JSON)
    public jakarta.ws.rs.core.Response retryLand(@PathParam("id") String id,LandCommand input) {
        String subject=landOperator(input);
        var result=control.retryLand(new WorkItemControl.LandRequest(id,input.expectedRevision(),subject,input.note()));
        return jakarta.ws.rs.core.Response.status(result.status()).entity(result.body()).build();
    }
    @POST @Path("/{id}/stop-land") @RolesAllowed("spire-admin")
    @Consumes(MediaType.APPLICATION_JSON)
    public jakarta.ws.rs.core.Response stopLand(@PathParam("id") String id,LandCommand input) {
        String subject=landOperator(input);
        var result=control.stopLand(new WorkItemControl.LandRequest(id,input.expectedRevision(),subject,input.note()));
        return jakarta.ws.rs.core.Response.status(result.status()).entity(result.body()).build();
    }
    /** The verified operator a land command is recorded under; the revision is checked again under the item lock. */
    private String landOperator(LandCommand input) {
        if(input==null || input.expectedRevision()<1)throw new BadRequestException("The current work-item revision is required");
        String subject=dev.codespire.orchestrator.security.OidcSubjects.of(identity);
        if(subject.isBlank())throw new ForbiddenException("A verified operator identity is required");
        return subject;
    }
    public record Profile(UUID id, String name, long version) {}
    /**
     * @param generation the attempt this entry belongs to. A re-admitted item keeps its history, so a
     *     decision from an earlier attempt must not read as approval of the current one.
     * @param gateArtifact what the gate binds: the head for land, so two approvals of one phase read apart
     * @param gateChannel where the resolver answered; a dashboard resolver is an OIDC subject, see {@link View#operators}
     * @param operator the operator of a land command (Stop land, Retry land), null on any other entry
     * @param note the note that land command carried
     */
    public record Milestone(long sequence, String type, String reason, Instant occurredAt,String phase,String workflowStatus,
                            UUID attemptId,UUID gateId,String gateState,String resolver,long generation,
                            String gateArtifact,String gateChannel,String operator,String note) {}
    public record Build(UUID attemptId,String state,String runId,String reason,long generation) {}
    public record View(String id, UUID sourceId, UUID repositoryId, String repository, String issueKey, String trackerUrl,
                       long generation, String phase, String workflowStatus, String reason, Profile profile, long revision,
                       Instant updatedAt, List<WorkPolicy.IgnoredLabel> ignoredLabels, List<Milestone> events,
                       Map<WorkPolicy.Phase,String> effectiveModes, Map<WorkPolicy.Phase,String> admittedModes,
                       String policyReason, Profile ceiling, List<WorkPolicy.AppliedLabel> appliedLabels,
                       WorkPolicyLimits effectiveLimits,WorkPolicyLimits admittedLimits,WorkGate gate,WorkProgress progress,
                       WorkPreparation preparation,List<Build> builds,WorkControl control,
                       /**
                        * Who the ids on this item's labels are, as the tracker last observed them.
                        * The label carries the stable provider id, which is the only thing safe to
                        * store; a screen that shows it alone tells the operator "actor 900123".
                        * Resolved at read time from the source's allowed people, so a renamed handle
                        * is right on the next read and no observed name is ever persisted here.
                        */
                       List<WorkSourceRegistry.Person> people,
                       /**
                        * Why the system has not composed this item's task yet, when it has tried. It sits
                        * beside the workflow reason rather than inside it: an automatic failure written
                        * into the item's own reason would stop the sweep from ever picking it up again.
                        */
                       WorkPreparationSweep.Health preparationHealth,
                       /** The latest land attempt of this generation (M4 land, spec §7.10); null until land is approved. */
                       LandView land,
                       /**
                        * The operators this history names (gate resolvers, land command operators) as they last signed
                        * in, so the screen shows a name and not a subject. Never an email: the directory keeps none.
                        */
                       List<dev.codespire.orchestrator.operator.OperatorDirectory.Operator> operators,
                       /** The factory writes this item's specification and plan (M4 slice 3), so readmit may regenerate them. */
                       boolean generated, WorkRefusalAnswers.RefusalDecision refusalDecision) {}

    /**
     * @param message GitHub's own words when it refused, so the operator reads the cause and not a code
     * @param checks the check summary last read, for "n of m done" and the failed names
     * @param branchDeleted true once the branch is gone, false when deleting it gave up, null before
     * @param attempt the counted land fixes of this generation; a branch behind its base is fixed without counting
     * @param attemptsAllowed the smaller of the repository's fix attempts and the build runs the item has left (§7.5)
     * @param fixInProgress a land fix is running; readmit is refused then, and the screen cannot see the history that says so
     * @param handedOver land handed the item to the operator: Retry land and Stop land are the ways on
     * @param stoppable Stop land may end the item now
     */
    public record LandView(String state,String reason,String message,dev.codespire.contract.port.PullRequestLander.CheckSummary checks,
                           String method,String ticketRule,Boolean branchDeleted,String note,int attempt,int attemptsAllowed,boolean fixInProgress,
                           boolean handedOver,boolean stoppable) {}

    /**
     * Only the people whose ids are already on this item's labels. The source's allowlist is
     * authorization configuration and the item view reaches viewers, so it is not repeated per item;
     * an id the view already carries gains only the handle the tracker observed for it.
     */
    static List<WorkSourceRegistry.Person> labelAppliers(List<WorkSourceRegistry.Person> allowed,List<WorkPolicy.AppliedLabel> applied) {
        Set<String> referenced=applied.stream().map(WorkPolicy.AppliedLabel::actorId).collect(java.util.stream.Collectors.toSet());
        return allowed.stream().filter(person->referenced.contains(person.providerUserId())).toList();
    }
    /**
     * @param composedSha256 the digest a specification composed from THIS ticket text would carry. The
     *     screen compares it with the pinned one to say "the ticket changed after it was prepared"
     *     without re-hashing anything in a browser, and without changing the bytes that were approved.
     */
    /**
     * @param composedSha256 what a specification composed from THIS ticket text would hash to, or null
     *     when the ticket could not be one at all
     * @param composedRefusal why it could not, when {@code composedSha256} is null. Without this an
     *     emptied or oversized ticket looked exactly like a ticket that still matches what was
     *     prepared, and the drift notice quietly disappeared at the moment it was most needed.
     */
    public record Tracker(String title, String body, String trackerStatus, String composedSha256,
                          String composedRefusal) {
        public Tracker(String title, String body, String trackerStatus, String composedSha256) {
            this(title, body, trackerStatus, composedSha256, null);
        }
    }

    @GET
    public ListPage<View> list(@QueryParam("offset") String offset, @QueryParam("limit") String limit,
                               @QueryParam("status") String status) {
        // counts: items per workflow status across every page, so a filter can say how many rows it holds before it is
        // chosen, and a band can say how many items need a person.
        PageParams page = PageParams.parse(offset, limit);
        // A screen groups several statuses under one filter ("needs you" is approval, input and
        // suspension), so the filter accepts a comma-separated set rather than one status.
        String[] statuses = status == null || status.isBlank() ? null
                : Arrays.stream(status.split(",")).map(String::trim).filter(value -> !value.isEmpty()).distinct().toArray(String[]::new);
        if (statuses != null && (statuses.length == 0 || statuses.length > 10)) throw new BadRequestException("Name between one and ten workflow statuses");
        try (Connection c = dataSource.getConnection()) {
            long total;
            try (PreparedStatement ps = c.prepareStatement("SELECT count(*) FROM work_item WHERE (?::text[] IS NULL OR workflow_status = ANY(?::text[]))")) {
                var array = statuses == null ? null : c.createArrayOf("text", statuses);
                ps.setArray(1,array);ps.setArray(2,array);try(ResultSet rs=ps.executeQuery()){rs.next();total=rs.getLong(1);}
            }
            Map<String,Long> counts = new TreeMap<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT workflow_status,count(*) FROM work_item GROUP BY workflow_status");ResultSet rs=ps.executeQuery()) {
                while (rs.next()) counts.put(rs.getString(1), rs.getLong(2));
            }
            List<View> items = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT id FROM work_item WHERE (?::text[] IS NULL OR workflow_status = ANY(?::text[])) ORDER BY updated_at DESC,id LIMIT ? OFFSET ?")) {
                var array = statuses == null ? null : c.createArrayOf("text", statuses);
                ps.setArray(1,array);ps.setArray(2,array);ps.setInt(3, page.limit()); ps.setInt(4, page.offset());
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) items.add(get(rs.getString(1))); }
            }
            return new ListPage<>(items, total, page.offset(), page.limit(), counts);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    @GET @Path("/{id}")
    public View get(@PathParam("id") String id) {
        List<EventEnvelope> events;
        try { events = store.history(id); }
        catch (IllegalArgumentException invalid) { throw new NotFoundException(); }
        if (events.isEmpty()) throw new NotFoundException();
        WorkItemEvent item = (WorkItemEvent) events.getLast().payload();
        WorkSourceRegistry.Source source = sources.get(item.sourceId()).orElseThrow(NotFoundException::new);
        WorkPolicy.Profile selected = item.policy().selected();
        return new View(id, item.sourceId(), item.repositoryId(), source.repository().full(), item.issue().issueKey(), item.issue().link().toString(),
                item.generation(), item.phase(), item.workflowStatus(), item.reason(),
                selected == null ? null : new Profile(selected.id(), selected.name(), selected.version()), events.size(), events.getLast().occurredAt(),
                item.policy().ignored(), WorkItemMilestones.of(events),
                item.policy().effective(), item.admittedModes(), item.policy().reason(), item.policy().ceiling() == null ? null
                        : new Profile(item.policy().ceiling().id(), item.policy().ceiling().name(), item.policy().ceiling().version()), item.policy().applied(),
                item.policy().limits(),item.admittedLimits(),item.gate(),item.progress(),item.preparation(),builds(id),item.control(),labelAppliers(source.allowedPeople(),item.policy().applied()),
                sweep.health(id,item.generation()).orElse(null),land(id,item,events),operators.named(WorkItemMilestones.operatorSubjects(events)),
                item.draft()!=null,refusals.decisionOf(item));
    }

    @Inject dev.codespire.orchestrator.operator.OperatorDirectory operators;

    @Inject WorkLandEffects landing;
    @Inject dev.codespire.orchestrator.factory.LandSettings landSettings;

    /** The latest land attempt of this generation, its detail decrypted for the operator; null before land is approved. */
    private LandView land(String id,WorkItemEvent item,List<EventEnvelope> events) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(
                "SELECT effect_id,state,reason,detail,method,note,ticket_note FROM work_land_effect WHERE work_item_id=? AND generation=? ORDER BY created_at DESC,effect_id LIMIT 1")) {
            ps.setString(1,id);ps.setLong(2,item.generation());
            try(ResultSet rs=ps.executeQuery()) {
                boolean attempted=rs.next();
                // A land gate with no attempt yet still says what approving it will do (spec §7.10).
                if(!attempted && !"land".equals(item.phase()))return null;
                LandBudget budget=landBudget(item,events);
                dev.codespire.orchestrator.factory.LandSettings.Settings saved=budget.saved();
                if(!attempted)return new LandView("not_started",null,null,null,dev.codespire.orchestrator.factory.LandSettings.wire(saved.mergeMethod()),
                        dev.codespire.orchestrator.factory.LandSettings.wire(saved.ticketRule()),null,null,budget.attempt(),budget.allowed(),budget.fixing(),
                        dev.codespire.contract.work.WorkItemLifecycle.landHandedOver(item),dev.codespire.contract.work.WorkItemLifecycle.landStoppable(item));
                return attemptedLand(rs,item,budget);
            }
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    /** The saved land settings, the counted fix attempts of this generation, the attempts it may still spend, and whether a fix runs. */
    private record LandBudget(dev.codespire.orchestrator.factory.LandSettings.Settings saved,int attempt,int allowed,boolean fixing) {}
    private LandBudget landBudget(WorkItemEvent item,List<EventEnvelope> events) {
        List<WorkItemEvent> facts=WorkItemTransitions.facts(events);
        int attempt=(int)facts.stream().filter(event->event.generation()==item.generation() && "LAND_FIX_REQUESTED".equals(event.milestone())
                && dev.codespire.contract.work.WorkItemLifecycle.LAND_FIX_COUNTED.contains(event.reason())).count();
        long runsLeft=Math.max(0,item.policy().limits().maxRunsPerItem()-item.progress().runs());
        dev.codespire.orchestrator.factory.LandSettings.Settings saved=landSettings.get(item.repositoryId());
        return new LandBudget(saved,attempt,(int)Math.min(saved.fixAttempts(),runsLeft),dev.codespire.contract.work.WorkItemLifecycle.landFixInProgress(facts));
    }
    /** The land row {@code rs} stands on, as the operator reads it. */
    private LandView attemptedLand(ResultSet rs,WorkItemEvent item,LandBudget budget) throws SQLException {
        dev.codespire.orchestrator.factory.LandSettings.Settings saved=budget.saved();
        boolean handedOver=dev.codespire.contract.work.WorkItemLifecycle.landHandedOver(item);
        WorkLandEffects.Detail detail=landing.detail(rs.getObject(1,UUID.class),rs.getBytes(4));
        String state=rs.getString(2),note=rs.getString(6),method=rs.getString(5);
        // Stop land reaches a land that sent no merge yet; the transition refuses the row of the item's own attempt.
        boolean stoppable=dev.codespire.contract.work.WorkItemLifecycle.landStoppable(item)
                || "land".equals(item.phase()) && "active".equals(item.workflowStatus()) && WorkLandEffects.BEFORE_MERGE.contains(state)
                && rs.getObject(1,UUID.class).equals(item.progress().attemptId());
        Boolean deleted="done".equals(state) && "branch_delete_failed".equals(note)?Boolean.FALSE:"done".equals(state) && note==null?Boolean.TRUE:null;
        return new LandView(state,rs.getString(3),detail==null?null:detail.message(),detail==null?null:detail.checks(),
                method==null?dev.codespire.orchestrator.factory.LandSettings.wire(saved.mergeMethod()):method,
                // One note is shown: a branch that would not delete matters more than a ticket left open (A1).
                dev.codespire.orchestrator.factory.LandSettings.wire(saved.ticketRule()),deleted,note==null?rs.getString(7):note,
                budget.attempt(),budget.allowed(),budget.fixing(),handedOver,stoppable);
    }

    @Inject WorkPreparationSweep sweep;

    private List<Build> builds(String id) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT attempt_id,state,run_id,reason,generation FROM work_run_effect WHERE work_item_id=? ORDER BY created_at,attempt_id")) {
            ps.setString(1,id);try(ResultSet rs=ps.executeQuery()) {
                List<Build> rows=new ArrayList<>();while(rs.next())rows.add(new Build(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getLong(5)));return List.copyOf(rows);
            }
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }

    @Inject WorkPreparationComposer composer;

    /** The digest, or the rule that stops this ticket being a specification — never neither. */
    private record Composed(String sha256, String refusal) {}

    private Composed composedDigest(dev.codespire.worksource.WorkTicket ticket) {
        try { return new Composed(dev.codespire.contract.work.WorkPreparation.digest(composer.specification(ticket)), null); }
        catch (WorkPreparationComposer.NotComposable notComposable) { return new Composed(null, notComposable.reason()); }
    }

    /**
     * One review fix batch as the item's journey shows it (artyomsv/code-spire#623): the round, the head the review held,
     * what the batch was asked to fix, the run that fixed it and its verify outcome, the head the next review saw and how
     * many targets it still holds, what the fixer left, and why the item was handed over.
     */
    public record ReviewFixView(String id,int round,long pullRequest,String reviewedHead,String fixedHead,String state,String reason,String note,
                                List<WorkReviewFixes.Target> targets,List<WorkReviewFixes.Left> left,Integer stillOpen,boolean sameModel,
                                java.time.Instant createdAt,String runId,String verification) {}

    @GET @Path("/{id}/review-fixes")
    public List<ReviewFixView> reviewFixes(@PathParam("id") String id) {
        get(id);
        List<EventEnvelope> events=store.history(id);
        WorkItemEvent item=(WorkItemEvent)events.getLast().payload();
        List<WorkItemEvent> facts=WorkItemTransitions.facts(events);
        List<ReviewFixView> views=new java.util.ArrayList<>();
        for(WorkReviewFixes.Batch batch:reviewFixes.list(id,item.generation())) {
            String runId=null,verification=null;
            boolean after=false;
            for(WorkItemEvent event:facts) {
                if(event.generation()!=item.generation())continue;
                if(dev.codespire.contract.work.WorkItemLifecycle.REVIEW_FIX_REQUESTED.equals(event.milestone()))
                    after=batch.id().equals(event.progress().attemptId());
                else if(after && runId==null && "BUILD_DISPATCH_CLAIMED".equals(event.milestone()) && event.control()!=null)runId=event.control().runId();
                else if(after && verification==null && "verify".equals(event.phase()) && event.progress().execution()!=null
                        && event.progress().execution().verification()!=null)verification=event.progress().execution().verification().outcome().name();
            }
            views.add(new ReviewFixView(batch.id().toString(),batch.round(),batch.pullRequest(),batch.reviewedHead(),batch.fixedHead(),batch.state(),
                    batch.reason(),batch.note(),batch.targets(),batch.left(),batch.stillOpen(),batch.sameModel(),batch.createdAt(),runId,verification));
        }
        return views;
    }

    @GET @Path("/{id}/tracker")
    public Tracker tracker(@PathParam("id") String id) {
        get(id);
        WorkItemEvent item = store.load(id);
        WorkSourceRegistry.Source source = sources.get(item.sourceId()).orElseThrow(NotFoundException::new);
        FutureTask<WorkSource.Fetch> task = new FutureTask<>(() -> sources.client(source).fetch(item.issue()));
        Thread.ofVirtual().start(task);
        try {
            WorkSource.Fetch result = task.get(20, TimeUnit.SECONDS);
            if (result instanceof WorkSource.Fetch.Found found) {
                Composed composed = composedDigest(found.ticket());
                return new Tracker(found.ticket().title(), found.ticket().body(), found.ticket().trackerStatus(),
                        composed.sha256(), composed.refusal());
            }
        } catch (Exception failure) {
            task.cancel(true);
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        throw new ServiceUnavailableException("Tracker unavailable; durable workflow is still available");
    }
}
