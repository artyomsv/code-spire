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
import java.util.function.Function;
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
    public record Resume(long expectedRevision,boolean readmit,String note,boolean regenerate,String choice,String binding) {
        public Resume(long revision,boolean readmit) {this(revision,readmit,null,false,null,null);}
    }
    @POST @Path("/{id}/resume") @RolesAllowed("spire-admin")
    @Consumes(MediaType.APPLICATION_JSON)
    public jakarta.ws.rs.core.Response resume(@PathParam("id") String id,Resume input) {
        if(input==null || input.expectedRevision()<1)throw new BadRequestException("The current work-item revision is required");
        String subject=dev.codespire.orchestrator.security.OidcSubjects.of(identity);
        if(subject.isBlank())throw new ForbiddenException("A verified operator identity is required");
        var item=store.load(id);
        WorkItemTransitions.Outcome result;
        if(input.choice()!=null || input.binding()!=null || item!=null && "suspended".equals(item.workflowStatus())) {
            if(input.readmit() || input.regenerate() || input.choice()==null)
                throw new BadRequestException("Choose a suspended resume option without readmit or regenerate");
            ResumeOptions.Choice choice;
            try { choice=ResumeOptions.Choice.valueOf(input.choice()); }
            catch(IllegalArgumentException unknown) { throw new BadRequestException("Unknown resume choice"); }
            result=control.resume(id,subject,new WorkItemControl.ResumeRequest(choice,input.expectedRevision(),input.binding(),input.note()));
        } else result=input.readmit() && input.regenerate()?drafts.regenerate(id,input.expectedRevision())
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
     * @param operator the operator of a command (Stop, Retry land) or of a raise of the limits, null on any other entry
     * @param note the note that command carried
     * @param raise what a raise of the limits changed, null on any other entry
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
    /** One item. A row of the list has the same shape and leaves out what {@link #row} names. */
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
                       boolean generated, boolean pushObservedAfterStop, WorkRefusalAnswers.RefusalDecision refusalDecision,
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
                       Long maxRepairs,
                       /** The pull request as the periodic read saw it last, to show and never to decide on; null before that, and in the list. */
                       WorkPullRequestStates.State pullRequestState,
                       /** What the factory pushed to it in this attempt, the oldest first; null when the history cannot be read. */
                       List<WorkPushes.Push> pushes) {}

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
        Map<UUID, WorkSourceRegistry.Source> read = new HashMap<>();
        Function<UUID, WorkSourceRegistry.Source> bySource = id -> read.computeIfAbsent(id, this::sourceOf);
        return new ListPage<>(items.items().stream().map(item -> listed(item, moment.places(), bySource)).toList(), items.total(),
                items.offset(), items.limit(), items.counts());
    }

    /** One row of the list. A search shows the item's row when no view can be made of its history, whatever is wrong with it. */
    private View listed(WorkItemSnapshot.Facts facts, Map<String, FactoryQueueView.Place> places, Function<UUID, WorkSourceRegistry.Source> bySource) {
        UnreadableWorkItem fallback = facts.fallback();
        if (fallback == null) return row(facts, places, bySource);
        if (!facts.events().isEmpty()) {
            try { return UnreadableWorkItem.whole(row(facts, places, bySource)); }
            catch (RuntimeException damaged) {
                // Without the exception: its message can quote the event.
                LOG.warnf("Work item %s has a damaged history (%s), so a search shows its row alone", facts.id(), damaged.getClass().getSimpleName());
            }
        }
        return fallback.view(facts, bySource.apply(fallback.sourceId()).repository().full());
    }

    /**
     * How the item stands, from its newest event. What only the whole history or a read of its own tells is left out, so a
     * page of 50 rows stays a small read: the milestones, the land, the pushes, the pull request and the names of people.
     * The item's page has them.
     */
    private static View row(WorkItemSnapshot.Facts facts, Map<String, FactoryQueueView.Place> places, Function<UUID, WorkSourceRegistry.Source> bySource) {
        if (facts.events().isEmpty()) throw new NotFoundException();
        EventEnvelope newest = facts.events().getLast();
        WorkItemEvent item = (WorkItemEvent) newest.payload();
        WorkPolicy.Selection policy = item.policy();
        // The snapshot reads the whole history for these reasons only, and a limit read from less can be wrong.
        LimitStop limitStop = WorkLimitStop.namesReviewLimit(item.reason()) ? WorkLimitRaises.stopShown(facts.events()) : null;
        return new View(facts.id(), item.sourceId(), item.repositoryId(), bySource.apply(item.sourceId()).repository().full(), item.issue().issueKey(),
                item.issue().link().toString(), item.generation(), item.phase(), item.workflowStatus(), item.reason(), profileOf(item),
                newest.sequence() + 1, newest.occurredAt(), policy.ignored(), List.of(), policy.effective(), item.admittedModes(), policy.reason(),
                profile(policy.ceiling()), policy.applied(), policy.limits(), item.admittedLimits(), item.gate(), item.progress(), item.preparation(),
                facts.builds(), item.control(), List.of(), facts.preparationHealth(), null, List.of(), item.draft() != null, false, null,
                places.get(facts.id()), facts.costs(), facts.preparing(), null, facts.title(), limitStop, null,
                item.maxRepairs(), null, null);
    }

    /** What the labels select now, else what the item was admitted with: a label removed later does not change what the item used. */
    private static Profile profileOf(WorkItemEvent item) {
        WorkPolicy.Profile selected = item.policy().selected();
        return profile(selected == null ? item.admittedProfile() : selected);
    }

    private static Profile profile(WorkPolicy.Profile named) {
        return named == null ? null : new Profile(named.id(), named.name(), named.version());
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
        return new View(id, item.sourceId(), item.repositoryId(), source.repository().full(), item.issue().issueKey(), item.issue().link().toString(),
                item.generation(), item.phase(), item.workflowStatus(), item.reason(),
                profileOf(item), events.size(), events.getLast().occurredAt(),
                item.policy().ignored(), WorkItemMilestones.of(events),
                item.policy().effective(), item.admittedModes(), item.policy().reason(), profile(item.policy().ceiling()), item.policy().applied(),
                item.policy().limits(),item.admittedLimits(),item.gate(),item.progress(),item.preparation(),facts.builds(),item.control(),labelAppliers(source.allowedPeople(),item.policy().applied()),
                facts.preparationHealth(),land.of(id,item,events),operators.named(WorkItemMilestones.operatorSubjects(events)),
                item.draft()!=null,store.pushObservedAfterStop(item),refusals.decisionOf(item),places.get(id),facts.costs(),facts.preparing(),DeliveredPullRequest.of(events),facts.title(),WorkLimitRaises.stopShown(events),retry,item.maxRepairs(),facts.pullRequest(),WorkPushes.of(events));
    }

    private WorkSourceRegistry.Source sourceOf(UUID id) {
        return sources.get(id).orElseThrow(NotFoundException::new);
    }

    @Inject dev.codespire.orchestrator.operator.OperatorDirectory operators;

    @Inject WorkLandView land;

    @Inject WorkAutomaticRetryView automaticRetry;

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
