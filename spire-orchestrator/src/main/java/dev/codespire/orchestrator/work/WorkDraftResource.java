package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.AgentInternet;
import dev.codespire.contract.work.WorkDraft;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.orchestrator.factory.AgentInternetSettings;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.CheckTools;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

/**
 * A generated item's draft for the dashboard (M4 slice 3, §6.10): the written specification and plan, decrypted, each
 * with its digest and the state of the ticket comment that carries it, the plan's steps in order, and the revisions used.
 * Admin only, as the preparation evidence is: the text may quote the repository.
 */
@Path("/api/work-items/{id}/draft")
@RolesAllowed("spire-admin")
@Produces(MediaType.APPLICATION_JSON)
public class WorkDraftResource {
    @Inject WorkItemStore store;
    @Inject WorkItemArtifacts artifacts;
    @Inject WorkSourceEffects effects;
    @Inject AgentInternetSettings internet;

    /** The comment's outbox state, and what the tracker returned for it once sent; null until then. */
    public record Comment(String state, String ref) {}
    public record Written(String text, String sha256, Comment comment) {}
    public record Revisions(int specification, int plan) {}
    /** The plan as written, and its steps in order. */
    public record Plan(String text, String sha256, Comment comment, List<WorkArtifacts.Step> steps, List<String> operatorActions, PlanReview review) {
        public Plan(String text, String sha256, Comment comment, List<WorkArtifacts.Step> steps) {
            this(text, sha256, comment, steps, List.of(), null);
        }

        public Plan {
            operatorActions = operatorActions == null ? List.of() : List.copyOf(operatorActions);
        }
    }
    /**
     * @param ticketLink the ticket, which the screen links while the comment has no address of its own
     * @param agentInternet what the build's agent may open, null for as installed. The repository's setting now: a save
     *     of it changes the setup's revision, which refuses a draft made before, so what is shown is what is registered
     * @param checksDeclared whether the repository's build setup has a check command now. With none, no build of
     *     the plan is verified, and the plan decision is the last moment to say so before a run is spent
     * @param toolchain the toolchain image the build setup names now, or null for the harness's own image. As with the
     *     internet setting, a change of it changes the setup's revision, which refuses a draft made before
     * @param setupChanged whether that has happened: the setup was saved since the draft was made and no build is prepared
     *     from it yet. Approving it then starts nothing, so neither the settings above nor the checks may be shown as what is approved
     * @param checks the check commands of the build setup now, each with its tools, in order. The images of the tools are
     *     bound when the approval is registered, so until then there is no digest to show
     * @param toolNames the short names of those tools, by id ({@link CheckTools#names})
     * @param toolsRefusal why those tools have no images in this release, or null. Approving the plan then starts no build
     */
    public record View(Written specification, Plan plan, Revisions revisions, String ticketLink, AgentInternet agentInternet,
                       boolean checksDeclared, String toolchain, boolean setupChanged, List<Check> checks,
                       Map<String, String> toolNames, String toolsRefusal) {}
    /** @param tools the ids of its tools; empty when it runs in the agent image */
    public record Check(String command, List<String> tools) {}
    @Inject BuildDefaults buildDefaults;
    @Inject CheckTools checkTools;

    @GET
    public View read(@PathParam("id") String id) {
        List<EventEnvelope> history = store.history(id);
        if (history.isEmpty()) throw new NotFoundException();
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        WorkDraft draft = item.draft();
        if (draft == null) throw new WebApplicationException(Response.status(404).type(MediaType.APPLICATION_JSON)
                .entity(Map.of("reason", "draft_missing")).build());
        BuildDefaults.Defaults setup = buildDefaults.get(item.repositoryId());
        return new View(written(history, item, draft.specification()), plan(history, item, draft),
                new Revisions(draft.specificationRevisions(), draft.planRevisions()), item.issue().link().toString(),
                internet.get(item.repositoryId()).setting(), !setup.verifyCommands().isEmpty(), setup.toolchain(),
                setupChanged(item, setup), checks(setup),
                checkTools.names(setup.verifyTools().stream().flatMap(List::stream)), checkTools.refusal(setup).orElse(null));
    }

    private static List<Check> checks(BuildDefaults.Defaults setup) {
        return IntStream.range(0, setup.verifyCommands().size())
                .mapToObj(index -> new Check(setup.verifyCommands().get(index), setup.verifyTools().get(index))).toList();
    }

    /** The comparison the plan's dispatch and its registration make. A draft with nothing written names no revision yet. */
    private static boolean setupChanged(WorkItemEvent item, BuildDefaults.Defaults setup) {
        return item.preparation() == null && item.draft().specification() != null
                && item.draft().setupRevision() != setup.revision();
    }

    private Written written(List<EventEnvelope> history, WorkItemEvent item, WorkPreparation.Artifact artifact) {
        if (artifact == null) return null;
        String text = artifacts.read(item.workItemId(), artifact.storedId())
                .orElseThrow(() -> new IllegalStateException("Work item " + item.workItemId() + " names an artifact it does not store"));
        return new Written(text, artifact.sha256(), comment(history, artifact));
    }

    private Plan plan(List<EventEnvelope> history, WorkItemEvent item, WorkDraft draft) {
        Written written = written(history, item, draft.plan());
        if (written == null) return null;
        PlanRules.Checked checked = PlanRules.replay(written.text(),
                new PlanRules.Bound(WorkPreparation.STEPS_BINDING, draft.specification().sha256(), Long.MAX_VALUE));
        return new Plan(written.text(), written.sha256(), written.comment(), checked.steps(), checked.operatorActions(),
                draft.planApproved() ? null : PlanReview.inspect(item, checked.steps()));
    }

    /**
     * The comment of the attempt that wrote this artifact; null when its tracker takes no comments. The plan's write
     * carries the specification too, so the artifact is matched to the phase that wrote it.
     */
    private Comment comment(List<EventEnvelope> history, WorkPreparation.Artifact artifact) {
        UUID attempt = WorkItemTransitions.facts(history).reversed().stream()
                .filter(event -> "DRAFT_ARTIFACT_WRITTEN".equals(event.milestone()) && event.draft() != null
                        && artifact.equals(event.draft().artifactFor(event.phase())))
                .map(event -> event.progress().attemptId()).findFirst().orElse(null);
        if (attempt == null) return null;
        WorkSourceEffects.Status status = effects.status(WorkSourceEffects.draftId(attempt));
        return status == null ? null : new Comment(status.state(), status.remoteId());
    }
}
