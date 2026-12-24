package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.factory.LandSettings;
import dev.codespire.orchestrator.readmodel.LandThreads.Listed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

/** Reads the land of a work item as its page shows it (M4 land, spec §7.10). */
@ApplicationScoped
public class WorkLandView {
    @Inject DataSource dataSource;
    @Inject WorkLandEffects effects;
    @Inject LandSettings settings;

    /** The latest land attempt of this generation, its detail decrypted for the operator; null before land is approved. */
    WorkItemResource.LandView of(String id,WorkItemEvent item,List<EventEnvelope> events) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(
                "SELECT effect_id,state,reason,detail,method,note,ticket_note,land_threads,cardinality(threads_resolved) FROM work_land_effect WHERE work_item_id=? AND generation=? ORDER BY created_at DESC,effect_id LIMIT 1")) {
            ps.setString(1,id);ps.setLong(2,item.generation());
            try(ResultSet rs=ps.executeQuery()) {
                boolean attempted=rs.next();
                // A land gate with no attempt yet still says what approving it will do (spec §7.10).
                if(!attempted && !"land".equals(item.phase()))return null;
                LandBudget budget=landBudget(item,events);
                boolean deciding=item.gate()!=null && "land".equals(item.gate().phase()) && "OPEN".equals(item.gate().state());
                List<Listed> threads=deciding?gateThreads(c,item):attempted?effects.listedThreads(id,rs.getBytes(8)):null;
                LandSettings.Settings saved=budget.saved();
                if(!attempted)return new WorkItemResource.LandView("not_started",null,null,null,LandSettings.wire(saved.mergeMethod()),
                        LandSettings.wire(saved.ticketRule()),null,null,budget.attempt(),budget.allowed(),budget.fixing(),
                        WorkItemLifecycle.landHandedOver(item),WorkItemLifecycle.landStoppable(item),threads,0,null);
                return attemptedLand(rs,item,budget,threads);
            }
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    /** The list an open land gate was opened with. */
    private List<Listed> gateThreads(Connection c,WorkItemEvent item) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("SELECT land_threads FROM work_item_gate WHERE id=?")) {
            ps.setObject(1,item.gate().id());
            try(ResultSet rs=ps.executeQuery()){return rs.next()?effects.listedThreads(item.workItemId(),rs.getBytes(1)):null;}
        }
    }
    /** The saved land settings, the counted fix attempts of this generation, the attempts it may still spend, and whether a fix runs. */
    private record LandBudget(LandSettings.Settings saved,int attempt,int allowed,boolean fixing) {}
    private LandBudget landBudget(WorkItemEvent item,List<EventEnvelope> events) {
        List<WorkItemEvent> facts=WorkItemTransitions.facts(events);
        int attempt=(int)facts.stream().filter(event->event.generation()==item.generation() && "LAND_FIX_REQUESTED".equals(event.milestone())
                && WorkItemLifecycle.LAND_FIX_COUNTED.contains(event.reason())).count();
        long runsLeft=Math.max(0,item.policy().limits().maxRunsPerItem()-item.progress().runs());
        LandSettings.Settings saved=settings.get(item.repositoryId());
        return new LandBudget(saved,attempt,(int)Math.min(saved.fixAttempts(),runsLeft),WorkItemLifecycle.landFixInProgress(facts));
    }
    /** The land row {@code rs} stands on, as the operator reads it. */
    private WorkItemResource.LandView attemptedLand(ResultSet rs,WorkItemEvent item,LandBudget budget,List<Listed> threads) throws SQLException {
        LandSettings.Settings saved=budget.saved();
        boolean handedOver=WorkItemLifecycle.landHandedOver(item);
        WorkLandEffects.Detail detail=effects.detail(rs.getObject(1,UUID.class),rs.getBytes(4));
        String state=rs.getString(2),note=rs.getString(6),method=rs.getString(5);
        // Stop land reaches a land that sent no merge yet; the transition refuses the row of the item's own attempt.
        boolean stoppable=WorkItemLifecycle.landStoppable(item)
                || "land".equals(item.phase()) && "active".equals(item.workflowStatus()) && WorkLandEffects.BEFORE_MERGE.contains(state)
                && rs.getObject(1,UUID.class).equals(item.progress().attemptId());
        Boolean deleted="done".equals(state) && "branch_delete_failed".equals(note)?Boolean.FALSE:"done".equals(state) && note==null?Boolean.TRUE:null;
        return new WorkItemResource.LandView(state,rs.getString(3),detail==null?null:detail.message(),detail==null?null:detail.checks(),
                method==null?LandSettings.wire(saved.mergeMethod()):method,
                // One note is shown: a branch that would not delete matters more than a ticket left open (A1).
                LandSettings.wire(saved.ticketRule()),deleted,note==null?rs.getString(7):note,
                budget.attempt(),budget.allowed(),budget.fixing(),handedOver,stoppable,
                threads,rs.getInt(9),detail==null?null:detail.blocks());
    }
}
