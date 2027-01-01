package dev.codespire.orchestrator.work;

import dev.codespire.contract.llm.HarnessPolicy;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.CheckTools;
import dev.codespire.orchestrator.factory.HarnessCatalogues;
import dev.codespire.orchestrator.factory.HarnessImage;
import dev.codespire.orchestrator.security.OidcSubjects;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.util.List;
import java.util.Map;

@Path("/api/work-items/{id}/preparation")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON) @Consumes(MediaType.APPLICATION_JSON)
public class WorkPreparationResource {
    private static final org.jboss.logging.Logger LOG=org.jboss.logging.Logger.getLogger(WorkPreparationResource.class);
    @Inject WorkItemStore store;
    @Inject WorkSourceRegistry sources;
    @Inject WorkArtifacts artifacts;
    @Inject WorkItemTransitions transitions;
    @Inject SecurityIdentity identity;
    @Inject dev.codespire.orchestrator.factory.FactoryConfig factoryConfig;
    @Inject dev.codespire.orchestrator.repository.RepositoryAccounts accounts;
    @Inject dev.codespire.orchestrator.provider.ProviderClients clients;
    @Inject WorkPreparationSweep sweep;
    @Inject dev.codespire.orchestrator.factory.BuildDefaults buildDefaults;
    @Inject dev.codespire.orchestrator.factory.AgentInternetSettings internet;
    @Inject HarnessCatalogues catalogues;
    @Inject CheckTools checkTools;
    public record Input(long expectedRevision,WorkPreparation.Artifact specification,WorkPreparation.Artifact plan,
                        String baseBranch,String baseCommit,String harness,String model) {}
    /**
     * The harnesses this deployment can run, each with the token types it can report: a key without an
     * agent image refuses at dispatch, and so does a model with no price for a type the harness reports.
     * {@code subscriptionHarnesses} and {@code buildHarnesses} are the ones a seat may pay for and that may build.
     */
    public record Options(java.util.List<String> harnesses, Map<String,java.util.List<String>> reportedTypes,
                          java.util.List<String> subscriptionHarnesses, java.util.List<String> buildHarnesses) {}
    public record Head(String branch,String commit) {}
    /**
     * The checked texts for this decision. A readmitted generated plan binds its own digest and
     * can have several steps. Supplied plans bind the preparation and carry a single instruction.
     */
    public record Evidence(String reason,String detail,String specification,String instruction,String binding,
                           PlanReview review,List<WorkArtifacts.Step> steps,List<String> operatorActions) {}

    @GET @Path("/evidence")
    public Evidence evidence(@PathParam("id") String id) {
        var item=store.load(id);if(item==null)throw new NotFoundException();
        if(item.preparation()==null)throw refused(409,"preparation_missing");
        var source=sources.get(item.sourceId()).orElseThrow(NotFoundException::new);
        var observed=artifacts.observe(source,id,item.preparation());
        boolean plan="plan".equals(item.phase());
        boolean reused=plan && item.draft()!=null && observed.failure()==null;
        return new Evidence(observed.failure(),observed.detail(),observed.specification(),observed.instruction(),
                plan ? WorkGate.artifactOf(item) : item.preparation().binding(),
                plan && observed.failure()==null ? PlanReview.inspect(item,observed.steps()) : null,
                reused ? observed.steps() : List.of(), reused ? observed.operatorActions() : List.of());
    }

    @GET @Path("/options")
    public Options options() {
        java.util.List<String> harnesses=factoryConfig.configuredAgentImages().keySet().stream().sorted().toList();
        return new Options(harnesses,harnesses.stream().collect(java.util.stream.Collectors.toMap(harness->harness,
                harness->dev.codespire.contract.llm.HarnessTokenReport.reportedBy(harness).stream().map(Enum::name).sorted().toList())),
                harnesses.stream().filter(HarnessPolicy::allowsSubscription).toList(),
                harnesses.stream().filter(HarnessPolicy::allowsBuilds).toList());
    }

    /**
     * The current head of one branch, read through the repository's own account.
     *
     * The approval binds a commit, so the operator had to paste 40 hex characters from a terminal and
     * could bind a tree nobody looked at. The forge answers the same question.
     */
    @GET @Path("/head")
    public Head head(@PathParam("id") String id,@QueryParam("branch") String branch) {
        if(branch==null || branch.isBlank())throw new BadRequestException("A base branch is required");
        var item=store.load(id);if(item==null)throw new NotFoundException();
        var observed=transitions.observe(item);
        if(observed.evidence().failure()!=null)throw refused(503,observed.evidence().failure());
        // A missing binding is configuration, not an outage: no retry fixes it, so it is not a 503.
        var account=accounts.resolve(item.repositoryId(),dev.codespire.orchestrator.provider.ProviderRole.FACTORY)
                .or(()->accounts.resolve(item.repositoryId(),dev.codespire.orchestrator.provider.ProviderRole.REVIEWER))
                .orElseThrow(()->refused(409,"repository_account_missing"));
        var scm=clients.diffSource(account);
        String name=branch.trim();
        // Only the forge call is caught. A fault in this service before it stays a 500, rather than
        // reading as a forge that could not answer.
        try {
            return new Head(name,scm.fetchBranchHead(observed.source().repository(),name));
        } catch(UnsupportedOperationException unsupported) {
            throw refused(501,"branch_head_unsupported");
        } catch(RuntimeException refusedByForge) {
            // A wrong branch name and a rejected credential both arrive here as a forge refusal whose
            // type differs per adapter, so the answer says "not confirmed" and names both causes.
            // Only the failure type is logged. Adapter messages carry request paths and response-body
            // snippets from the forge, and the branch is operator input, so neither goes to the log.
            LOG.warnf("work item %s: the forge did not confirm the requested branch (%s)",id,refusedByForge.getClass().getSimpleName());
            throw refused(502,"branch_head_unconfirmed");
        }
    }

    /** The same {reason} body the registration refusals use, so the screen can say what to change. */
    private static WebApplicationException refused(int status,String reason) {
        return new WebApplicationException(Response.status(status).type(MediaType.APPLICATION_JSON).entity(Map.of("reason",reason)).build());
    }

    @GET @Path("/reference")
    public WorkArtifacts.Reference reference(@PathParam("id") String id,@QueryParam("key") String key) {
        var item=store.load(id);if(item==null)throw new NotFoundException();
        try { return artifacts.resolve(sources.get(item.sourceId()).orElseThrow(NotFoundException::new),key); }
        catch(WorkArtifacts.ArtifactUnavailable unavailable) { throw new ServiceUnavailableException(unavailable.getMessage()); }
    }
    /**
     * Compose this item's task again from its ticket.
     *
     * <p>Offered because the specification is a SNAPSHOT of the ticket: an edit after preparation does
     * not change what was approved, and only a person can say whether the edit was meant for this task.
     * It supersedes an open decision, because the texts a new decision binds are new.
     */
    @POST @Path("/compose")
    public Response compose(@PathParam("id") String id,@QueryParam("expectedRevision") long expectedRevision) {
        // The revision the operator was LOOKING at, and it is REQUIRED. An earlier version accepted its
        // absence and checked it here, outside the transaction, which left the exact race the parameter
        // exists to close: between this read and the registration's own, a competing preparation could
        // open a newer gate that this stale call then superseded. It is now carried to the locked
        // comparison, and a caller that omits it is refused rather than exempted.
        if(expectedRevision<1)throw new BadRequestException("The current item revision is required");
        var item=store.load(id);if(item==null)throw new NotFoundException();
        String actor=OidcSubjects.of(identity);
        if(actor.isBlank())throw new ForbiddenException("A verified operator identity is required");
        var result=sweep.prepareAgain(id,expectedRevision,actor);
        return Response.status(result.prepared()?200:409).entity(Map.of("reason",result.reason())).build();
    }

    @POST public Response register(@PathParam("id") String id,Input input) {
        if(input==null || input.expectedRevision()<1)throw new BadRequestException("The current item revision is required");
        // Who is asking comes first: an unidentified caller is told nothing about the harness rules.
        String actor=OidcSubjects.of(identity);if(actor.isBlank())throw new ForbiddenException("A verified operator identity is required");
        // A harness that only reviews cannot build this item, so it is refused by name before anything is read.
        if(!HarnessPolicy.allowsBuilds(input.harness())) {
            throw refused(400,HarnessPolicy.HARNESS_REVIEWS_ONLY);
        }
        WorkPreparation preparation;
        WorkItemEvent item=store.load(id);if(item==null)throw new NotFoundException();
        // A hand-registered task verifies with the repository's checks too, copied and bound like the sweep's (M4):
        // without them no build of it would ever be verified.
        var checks=buildDefaults.get(item.repositoryId());
        checkTools.refusal(checks).ifPresent(reason->{ throw refused(400,reason); });
        try { preparation=new WorkPreparation(input.specification(),input.plan(),input.baseBranch(),input.baseCommit(),input.harness(),input.model(),actor,
                WorkPreparation.VERIFY_BINDING,null,null,checks.verifyCommands(),checks.verifyTimeoutSeconds())
                .withAgentInternet(internet.get(item.repositoryId()).setting())
                // The checks above are the setup's, so its image is too; a name belongs to one harness only.
                .withToolchain(input.harness()!=null && input.harness().equals(checks.harness())?checks.toolchain():null)
                .withCheckImages(checkTools.images(checks)); }
        catch(IllegalArgumentException | NullPointerException invalid) { throw new BadRequestException(invalid.getMessage()); }
        // The model was typed for this task, not checked with the setup, so the image it would run in is asked now, before
        // a person approves a build that the dispatch refuses.
        catalogues.refusal(new HarnessImage(preparation.harness(),preparation.toolchain()),preparation.model(),preparation.effort())
                .ifPresent(reason->{ throw refused(400,reason); });
        var result=transitions.prepare(id,input.expectedRevision(),preparation);
        // The reason is the contract other code keys on; the detail says which rule refused, so the
        // operator is told what to change instead of being handed one word for three plan rules.
        return Response.status(result.status()).entity(result.body()).build();
    }
}
