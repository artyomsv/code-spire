package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.worksource.*;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.concurrent.*;

/** Bounded transient reads through the selected tracker account; no artifact body is persisted here. */
@ApplicationScoped
public class WorkArtifacts {
    @Inject WorkSourceRegistry sources;
    @Inject ObjectMapper mapper;
    @Inject WorkItemArtifacts stored;
    /** One plan step (M4 slice 3, §6.4). A version-1 plan carries only an id and an instruction; its title is the id. */
    public record Step(String id,String title,String instruction,String doneWhen) {}
    public record Reference(WorkPreparation.Artifact artifact,String title) {}
    /**
     * A refusal carries the coarse {@code failure} other code keys on, plus the {@code detail} that
     * names which rule refused it. Three separate plan rules shared one reason, so an operator was
     * told "single_step_plan_required" for invalid JSON, for a stale specification digest and for a
     * second step alike, and had to guess which one they had hit.
     *
     * @param steps every step of the plan, in order; {@code instruction} is the first one's until steps are built one by one
     */
    public record Evidence(String failure,String specification,String instruction,String detail,List<Step> steps,
                           List<String> operatorActions) {
        public Evidence(String failure, String specification, String instruction, String detail, List<Step> steps) {
            this(failure, specification, instruction, detail, steps, List.of());
        }
        public Evidence(String failure,String specification,String instruction,String detail) { this(failure,specification,instruction,detail,java.util.List.of()); }
        public Evidence {
            steps = steps == null ? List.of() : List.copyOf(steps);
            operatorActions = operatorActions == null ? List.of() : List.copyOf(operatorActions);
        }
        public static Evidence absent() { return new Evidence(null,null,null,null); }
        static Evidence refused(String failure,String detail) { return new Evidence(failure,null,null,detail); }
    }
    public Reference resolve(WorkSourceRegistry.Source source,String key) {
        return bounded(()-> {
            WorkSource client=sources.client(source);
            WorkIssueLocation location=client.resolve(key);
            WorkTicket ticket=fetch(client,source,location);
            return new Reference(new WorkPreparation.Artifact(ticket.location(),WorkPreparation.digest(ticket.body())),ticket.title());
        });
    }
    /**
     * The texts a preparation binds, read again now.
     *
     * <p>A TRACKER artifact is fetched from the source and its body re-digested, because a ticket can be
     * edited after it was registered. A STORED artifact is read from this deployment's own rows, where
     * the bytes cannot change — the digest is still checked, because a row read for the wrong item, or
     * a preparation carried into a generation whose rows were never written, must refuse rather than
     * quietly approve something else.
     */
    public Evidence observe(WorkSourceRegistry.Source source,WorkPreparation preparation) {
        return observe(source,null,preparation);
    }

    public Evidence observe(WorkSourceRegistry.Source source,String workItemId,WorkPreparation preparation) {
        if(preparation==null)return Evidence.absent();
        try {
            return bounded(()-> {
                WorkSource client=sources.client(source);
                String specificationBody=body(client,source,workItemId,preparation.specification());
                String planBody=body(client,source,workItemId,preparation.plan());
                if(specificationBody==null || planBody==null)throw new ArtifactUnavailable();
                WorkTicket specification=new WorkTicket(preparation.specification().location(),"",specificationBody,null,java.util.Set.of());
                WorkTicket plan=new WorkTicket(preparation.plan().location(),"",planBody,null,java.util.Set.of());
                if(!preparation.specification().sha256().equals(WorkPreparation.digest(specification.body())))
                    return Evidence.refused("artifacts_changed","specification_changed");
                if(!preparation.plan().sha256().equals(WorkPreparation.digest(plan.body())))
                    return Evidence.refused("artifacts_changed","plan_changed");
                return approved(preparation, specification.body(), plan.body());
            });
        } catch(ArtifactUnavailable unavailable) { return Evidence.refused("artifacts_unavailable",null); }
    }

    /** The step limit was applied at acceptance. A later limit does not unmake an approved plan. */
    private Evidence approved(WorkPreparation preparation, String specification, String plan) {
        PlanRules.Bound bound = new PlanRules.Bound(preparation.bindingVersion(), preparation.specification().sha256(), Long.MAX_VALUE);
        PlanRules.Checked checked;
        if (preparation.bindingVersion() >= WorkPreparation.STEPS_BINDING) {
            checked = PlanRules.accept(plan, bound);
            if (!checked.valid()) return Evidence.refused("plan_invalid", checked.detail());
        } else {
            try { checked = PlanRules.check(mapper.readTree(plan), bound); }
            catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                return Evidence.refused("single_step_plan_required", "plan_not_json");
            }
            if (!checked.valid()) return Evidence.refused("single_step_plan_required", checked.detail());
        }
        return new Evidence(null, specification, checked.steps().getFirst().instruction(), null, checked.steps(), checked.operatorActions());
    }

    /**
     * One artifact's text: the live ticket for a TRACKER artifact, this deployment's own stored bytes
     * for a STORED one. A stored artifact without an owning item to authorize the read is refused.
     */
    private String body(WorkSource client,WorkSourceRegistry.Source source,String workItemId,WorkPreparation.Artifact artifact) {
        if(artifact.origin()!=WorkPreparation.Origin.STORED)return fetch(client,source,artifact.location()).body();
        if(workItemId==null)throw new ArtifactUnavailable();
        return stored.read(workItemId,artifact.storedId()).orElseThrow(ArtifactUnavailable::new);
    }

    private WorkTicket fetch(WorkSource client,WorkSourceRegistry.Source source,WorkIssueLocation location) {
        if(location==null || location.ref()==null || location.ref().type()!=source.type()
                || !source.origin().equals(location.ref().origin()) || !source.projectId().equals(location.ref().projectId()))
            throw new ArtifactUnavailable();
        if(!(client.fetch(location) instanceof WorkSource.Fetch.Found found))throw new ArtifactUnavailable();
        WorkTicket ticket=found.ticket();
        if(!ticket.location().ref().equals(location.ref()) || ticket.body()==null || ticket.body().isBlank() || ticket.body().length()>48*1024)
            throw new ArtifactUnavailable();
        return ticket;
    }
    private static <T> T bounded(Callable<T> operation) {
        FutureTask<T> task=new FutureTask<>(operation);Thread.ofVirtual().start(task);
        try { return task.get(20,TimeUnit.SECONDS); }
        catch(Exception failure) {
            task.cancel(true);
            if(failure instanceof InterruptedException)Thread.currentThread().interrupt();
            throw new ArtifactUnavailable();
        }
    }
    public static final class ArtifactUnavailable extends RuntimeException {
        ArtifactUnavailable() { super("Tracker artifacts are unavailable; check the references and selected source account"); }
    }
}
