package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.WorkItemCostReader.Costs;
import dev.codespire.orchestrator.web.ListPage;
import dev.codespire.worksource.*;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.jboss.logging.Logger;

@Path("/api/work-items")
@RolesAllowed({"spire-viewer", "spire-admin"})
@Produces(MediaType.APPLICATION_JSON)
public class WorkItemResource {
    private static final Logger LOG = Logger.getLogger(WorkItemResource.class);
    @Inject WorkItemSnapshot snapshot;
    @Inject WorkItemStore store;
    @Inject WorkRefusalAnswers refusals;
    @Inject WorkSourceRegistry sources;
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemControl control;
    @Inject WorkDraftTransitions drafts;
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
    public jakarta.ws.rs.core.Response stopLand(@PathParam("id") String id, WorkStopInput input) {
        if (input == null) throw new BadRequestException("A stop command is required");
        WorkItemTransitions.Outcome result = control.stopLand(input.request(id, identity));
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
<<<<<<< HEAD
     * @param operator the operator of a command (Stop, Retry land), null on any other entry
     * @param note the note that command carried
=======
     * @param operator the operator of a land command (Stop land, Retry land) or of a raise of the limits, null on any other entry
     * @param note the note that command carried
     * @param raise what a raise of the limits changed, null on any other entry
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
     */
    public record Milestone(long sequence, String type, String reason, Instant occurredAt,String phase,String workflowStatus,
                            UUID attemptId,UUID gateId,String gateState,String resolver,long generation,
                            String gateArtifact,String gateChannel,String operator,String note,Raise raise) {}
    /**
     * @param extraRuns all builds of the plan granted to the item so far
     * @param extraRepairs all repairs granted to the item so far
     * @param profiles every profile that the ticket's labels selected then, as the preview names them
     */
    public record Raise(WorkLimitRaise.Numbers from,WorkLimitRaise.Numbers to,boolean adopted,long extraRuns,
                        List<WorkLimitRaise.ProfileRef> profiles,WorkLimitRaise.ProfileRef ceiling,long extraRepairs) {}
    /**
     * @param limit the limit reached, null when the limits allow the item to go on again
     * @param buildKeptUntil when the finished build of an item that stopped at verify or deliver is given up at the latest,
     *     else null; {@link WorkLimitRaises#preview} says whether it was ended already
     */
    public record LimitStop(String limit,Instant buildKeptUntil) {}
    /** @param deliveryReason why the last permit of this build came back, while its delivery is open ({@link WorkDeliveryStores}), or null */
    public record Build(UUID attemptId,String state,String runId,String reason,long generation,String deliveryReason) {}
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
                       WorkPreparationAttempts.Health preparationHealth,
                       /** The latest land attempt of this generation (M4 land, spec §7.10); null until land is approved. */
                       LandView land,
                       /**
                        * The operators this history names (gate resolvers, command operators) as they last signed
                        * in, so the screen shows a name and not a subject. Never an email: the directory keeps none.
                        */
                       List<dev.codespire.orchestrator.operator.OperatorDirectory.Operator> operators,
                       /** The factory writes this item's specification and plan (M4 slice 3), so readmit may regenerate them. */
<<<<<<< HEAD
                       boolean generated, boolean pushObservedAfterStop, WorkRefusalAnswers.RefusalDecision refusalDecision) {}
=======
                       boolean generated, WorkRefusalAnswers.RefusalDecision refusalDecision,
                       /** The item's place in the line for a build slot; null when it does not wait for one. */
                       FactoryQueueView.Place queue, Costs costs,
                       /** The item waits for the factory's own next step, so no person is asked for anything. */
                       boolean preparing,
                       /** The newest pull request of this attempt, also while a later build runs; null before the first. */
                       dev.codespire.contract.scm.PullRequestRef pullRequest,
                       /** The ticket's title when it was last observed; null when there is none to show (docs/CONTRACT.md). */
                       String title,
                       /** Set while the item is stopped at a limit that an admin can raise (artyomsv/code-spire#755). */
                       LimitStop limitStop,
                       /** What Spire still starts by itself while the item waits for a person (artyomsv/code-spire#754); null in the list. */
                       WorkAutomaticRetryView.AutomaticRetry automaticRetry,
                       /** The repairs this item may have, granted ones included; null when its history cannot be read. */
                       Long maxRepairs) {}
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

    /**
     * @param message GitHub's own words when it refused, so the operator reads the cause and not a code
     * @param checks the check summary last read, for "n of m done" and the failed names
     * @param branchDeleted true once the branch is gone, false when deleting it gave up, null before
     * @param attempt the counted land fixes of this generation; a branch behind its base is fixed without counting
     * @param attemptsAllowed the counted fixes and those that may still start: the repository's fix attempts, held to the repairs the item has left (§7.5)
     * @param fixInProgress a land fix is running; readmit is refused then, and the screen cannot see the history that says so
     * @param handedOver land handed the item to the operator: Retry land and Stop land are the ways on
     * @param stoppable Stop land may end the item now
     * @param threads the reviewer's open threads that approving resolves: of the open land gate, else those the
     *     attempt shown may resolve; null when none were recorded or the approval did not show them, and none is resolved then
     *     (artyomsv/code-spire#655)
     * @param threadsResolved how many of them this attempt resolved
     * @param blocks the rules that held the merge back, and those that could not be read; null when nobody asked
     */
    public record LandView(String state,String reason,String message,dev.codespire.contract.port.PullRequestLander.CheckSummary checks,
                           String method,String ticketRule,Boolean branchDeleted,String note,int attempt,int attemptsAllowed,boolean fixInProgress,
                           boolean handedOver,boolean stoppable,List<dev.codespire.orchestrator.readmodel.LandThreads.Listed> threads,
                           int threadsResolved,dev.codespire.contract.port.PullRequestLander.MergeBlocks blocks) {}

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
     * @param composedSha256 what a specification composed from THIS ticket text would hash to, or null
     *     when the ticket could not be one at all; the screen compares it with the pinned one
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
    public ListPage<View> list(@BeanParam WorkItemListParams params) {
        return listed(params.query(null));
    }

    /** The list, searched. It changes nothing; it is a POST because an address is logged and a body is not (docs/SECURITY.md). */
    @POST @Path("/search")
    @Consumes(MediaType.APPLICATION_JSON)
    public ListPage<View> search(WorkItemSearchRequest request) {
        if (request == null) throw new BadRequestException("Name what to search for");
        return listed(request.query());
    }

    private ListPage<View> listed(WorkItemSnapshot.Query query) {
        var moment = snapshot.page(query);
        ListPage<WorkItemSnapshot.Facts> items = moment.read();
        return new ListPage<>(items.items().stream().map(item -> listed(item, moment.places())).toList(), items.total(),
                items.offset(), items.limit(), items.counts());
    }

    /** One row of the list. A search shows the item's row when no view can be made of its history, whatever is wrong with it. */
    private View listed(WorkItemSnapshot.Facts facts, Map<String, FactoryQueueView.Place> places) {
        UnreadableWorkItem fallback = facts.fallback();
        if (fallback == null) return view(facts, places, null);
        if (!facts.events().isEmpty()) {
            try { return UnreadableWorkItem.whole(view(facts, places, null)); }
            catch (RuntimeException damaged) {
                // Without the exception: its message can quote the event.
                LOG.warnf("Work item %s has a damaged history (%s), so a search shows its row alone", facts.id(), damaged.getClass().getSimpleName());
            }
        }
        return fallback.view(facts, sourceOf(fallback.sourceId()).repository().full());
    }

    @GET @Path("/{id}")
    public View get(@PathParam("id") String id) {
        WorkItemSnapshot.Moment<WorkItemSnapshot.Facts> moment;
        try { moment = snapshot.item(id); }
        catch (IllegalArgumentException invalid) { throw new NotFoundException(); }
        return view(moment.read(), moment.places(), automaticRetry.of(moment.read().events()));
    }

    /** The names, the land row and the settings are read here, a moment after the snapshot. */
    private View view(WorkItemSnapshot.Facts facts, Map<String, FactoryQueueView.Place> places, WorkAutomaticRetryView.AutomaticRetry retry) {
        String id = facts.id();
        List<EventEnvelope> events = facts.events();
        if (events.isEmpty()) throw new NotFoundException();
        WorkItemEvent item = (WorkItemEvent) events.getLast().payload();
        WorkSourceRegistry.Source source = sourceOf(item.sourceId());
        WorkPolicy.Profile selected = item.policy().selected();
        return new View(id, item.sourceId(), item.repositoryId(), source.repository().full(), item.issue().issueKey(), item.issue().link().toString(),
                item.generation(), item.phase(), item.workflowStatus(), item.reason(),
                selected == null ? null : new Profile(selected.id(), selected.name(), selected.version()), events.size(), events.getLast().occurredAt(),
                item.policy().ignored(), WorkItemMilestones.of(events),
                item.policy().effective(), item.admittedModes(), item.policy().reason(), item.policy().ceiling() == null ? null
                        : new Profile(item.policy().ceiling().id(), item.policy().ceiling().name(), item.policy().ceiling().version()), item.policy().applied(),
<<<<<<< HEAD
                item.policy().limits(),item.admittedLimits(),item.gate(),item.progress(),item.preparation(),builds(id),item.control(),labelAppliers(source.allowedPeople(),item.policy().applied()),
                sweep.health(id,item.generation()).orElse(null),land(id,item,events),operators.named(WorkItemMilestones.operatorSubjects(events)),
                item.draft()!=null,store.pushObservedAfterStop(item),refusals.decisionOf(item));
=======
                item.policy().limits(),item.admittedLimits(),item.gate(),item.progress(),item.preparation(),facts.builds(),item.control(),labelAppliers(source.allowedPeople(),item.policy().applied()),
                facts.preparationHealth(),land.of(id,item,events),operators.named(WorkItemMilestones.operatorSubjects(events)),
                item.draft()!=null,refusals.decisionOf(item),places.get(id),facts.costs(),facts.preparing(),DeliveredPullRequest.of(events),facts.title(),WorkLimitRaises.stopShown(events),retry,item.maxRepairs());
    }

    private WorkSourceRegistry.Source sourceOf(UUID id) {
        return sources.get(id).orElseThrow(NotFoundException::new);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    @Inject dev.codespire.orchestrator.operator.OperatorDirectory operators;

    @Inject WorkLandView land;

<<<<<<< HEAD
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
        // Stopping a sent merge ends the local attempt while observation continues.
        boolean stoppable=dev.codespire.contract.work.WorkItemLifecycle.landStoppable(item)
                || "land".equals(item.phase()) && "active".equals(item.workflowStatus())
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
=======
    @Inject WorkAutomaticRetryView automaticRetry;
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

    @Inject WorkPreparationComposer composer;

    /** The digest, or the rule that stops this ticket being a specification — never neither. */
    private record Composed(String sha256, String refusal) {}

    private Composed composedDigest(dev.codespire.worksource.WorkTicket ticket) {
        try { return new Composed(dev.codespire.contract.work.WorkPreparation.digest(composer.specification(ticket)), null); }
        catch (WorkPreparationComposer.NotComposable notComposable) { return new Composed(null, notComposable.reason()); }
    }

    private WorkItemEvent known(String id) {
        try { return Optional.ofNullable(store.load(id)).orElseThrow(NotFoundException::new); }
        catch (IllegalArgumentException invalid) { throw new NotFoundException(); }
    }

    @GET @Path("/{id}/tracker")
    public Tracker tracker(@PathParam("id") String id) {
        WorkItemEvent item = known(id);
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
