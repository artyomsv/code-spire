package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.WorkSourceDelivery;
import dev.codespire.contract.work.WorkItemEvent;
import java.time.Instant;
import dev.codespire.worksource.*;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/** Poll authenticated tracker comments where signed delivery is unavailable, without retaining prose. */
@ApplicationScoped
public class WorkActivityPoller {
    // Review and land follow delivery. A fix can carry the delivered PR back into build.
    // Only this generation's gates, attempts and deliveries keep a refused item in rotation.
    static final String NEEDS_ACTIVITY = """
            (w.workflow_status <> 'not_eligible' OR w.slot_reserved OR w.phase IN ('review','land')
                 OR EXISTS (SELECT 1 FROM work_item_gate g
                            WHERE g.work_item_id=w.id AND g.generation=w.generation AND g.state='OPEN')
                 OR EXISTS (SELECT 1 FROM work_phase_attempt a
                            WHERE a.work_item_id=w.id AND a.generation=w.generation AND a.state='started')
                 OR EXISTS (SELECT 1 FROM work_delivery_effect d
                            WHERE d.work_item_id=w.id AND d.generation=w.generation AND d.state <> 'refused')
                 OR (w.id,w.generation) IN (
                     SELECT a.work_item_id,a.generation FROM factory_run r
                     JOIN work_phase_attempt a ON a.id=r.work_phase_attempt_id
                     WHERE r.status IN ('queued','running','dispatch_uncertain','awaiting_delivery')))
            """;

    private static final String POLLABLE = "w.workflow_status NOT IN ('retired','completed') AND " + NEEDS_ACTIVITY;

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkSourceRegistry sources;
    @Inject WorkGateChannels gates;
    @Scheduled(every="${spire.work-activity-interval:30s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void drain() {
        List<String> ids=new ArrayList<>();
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("SELECT w.id FROM work_item w WHERE " + POLLABLE
                + " ORDER BY w.activity_polled_at NULLS FIRST,w.id LIMIT 20");var rs=ps.executeQuery()) {
            while(rs.next())ids.add(rs.getString(1));
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        for(String id:ids)try {poll(id);}catch(RuntimeException unavailable){
            var item=store.load(id);if(item!=null)sources.health(item.sourceId(),"activity_poll_unavailable");
        }
        finally {try(var c=dataSource.getConnection();var ps=c.prepareStatement(
                "UPDATE work_item w SET activity_polled_at=now() WHERE w.id=? AND " + POLLABLE)) {
            ps.setString(1,id);ps.executeUpdate();
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}}
    }
    public void poll(String id) {
        var history=store.history(id);if(history.isEmpty())return;
        var item=(WorkItemEvent)history.getLast().payload();var source=sources.get(item.sourceId()).orElseThrow();if(!source.enabled())return;
        // Before the client: building one costs a forge request, and most source types never poll.
        if(!sources.mayPollActivities(source))return;
        // Direct calls bypass selection, and a selected item may have gone idle since the drain began.
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("SELECT 1 FROM work_item w WHERE w.id=? AND w.revision=? AND " + POLLABLE)) {
            ps.setString(1,id);ps.setLong(2,history.getLast().sequence()+1);
            try(var rs=ps.executeQuery()){if(!rs.next())return;}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        var client=sources.client(source);if(!client.pollsActivities())return;
        Instant since=intervalStart(history);
        String cursor=null;Set<String> seen=new HashSet<>();
        for(int page=0;page<20;page++) {
            var result=client.activities(item.issue(),cursor);
            for(var activity:result.items()) {
                if(activity.occurredAt()==null || activity.occurredAt().isBefore(since))continue;
                gates.tracker(source,new WorkSourceDelivery(source.repositoryId(),source.id(),null,0,source.scm().providerType(),source.forgeOrigin(),
                        source.repository(),"poll:"+activity.id(),new WorkSourceSignal(source.scope(),item.issue(),null,activity)));
            }
            cursor=result.nextCursor();if(cursor==null)return;
            if(!seen.add(cursor))throw new WorkSourceException("Tracker activity pagination did not progress");
        }
        throw new WorkSourceException("Tracker activity pagination exceeded its bound");
    }
    // Keep the original baseline across active decisions, including refusals with outstanding work.
    private static Instant intervalStart(List<EventEnvelope> history) {
        int start=history.size()-1;
        while(start>0) {
            var previous=(WorkItemEvent)history.get(start-1).payload();
            if(Set.of("retired","completed").contains(previous.workflowStatus()))break;
            var progress=previous.progress();
            if("not_eligible".equals(previous.workflowStatus()) && !progress.reserved()
                    && !"started".equals(progress.attemptState())
                    && (previous.gate()==null || !"OPEN".equals(previous.gate().state()))
                    && !Set.of("review","land").contains(previous.phase())
                    && (progress.execution()==null || progress.execution().pullRequest()==null))break;
            start--;
        }
        return history.get(start).occurredAt();
    }
}
