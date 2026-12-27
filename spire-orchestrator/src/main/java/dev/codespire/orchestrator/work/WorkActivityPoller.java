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
    static final String NEEDS_ACTIVITY =
            "EXISTS (SELECT 1 FROM work_activity_interval i WHERE i.work_item_id=w.id)";

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkSourceRegistry sources;
    @Inject WorkGateChannels gates;
    @Scheduled(every="${spire.work-activity-interval:30s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void drain() {
        List<String> ids=new ArrayList<>();
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("SELECT w.id FROM work_item w WHERE " + NEEDS_ACTIVITY
                + " ORDER BY w.activity_polled_at NULLS FIRST,w.id LIMIT 20");var rs=ps.executeQuery()) {
            while(rs.next())ids.add(rs.getString(1));
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        for(String id:ids)try {poll(id);}catch(RuntimeException unavailable){
            var item=store.load(id);if(item!=null)sources.health(item.sourceId(),"activity_poll_unavailable");
        }
        finally {try(var c=dataSource.getConnection();var ps=c.prepareStatement(
                "UPDATE work_item w SET activity_polled_at=now() WHERE w.id=? AND " + NEEDS_ACTIVITY)) {
            ps.setString(1,id);ps.executeUpdate();
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}}
    }
    public void poll(String id) {
<<<<<<< HEAD
        var history=store.history(id);if(history.isEmpty() || WorkItemStore.retired(history))return;
        var item=store.load(id);var source=sources.get(item.sourceId()).orElseThrow();if(!source.enabled())return;
=======
        var history=store.history(id);if(history.isEmpty())return;
        var item=(WorkItemEvent)history.getLast().payload();var source=sources.get(item.sourceId()).orElseThrow();if(!source.enabled())return;
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        // Before the client: building one costs a forge request, and most source types never poll.
        if(!sources.mayPollActivities(source))return;
        // Direct calls bypass selection, and a selected item may have gone idle since the drain began.
        var interval=interval(id,history);
        if(interval==null)return;
        var client=sources.client(source);if(!client.pollsActivities())return;
        String cursor=null;Set<String> seen=new HashSet<>();
        for(int page=0;page<20;page++) {
            var result=client.activities(item.issue(),cursor);
            for(var activity:result.items()) {
                if(activity.occurredAt()==null || activity.occurredAt().isBefore(interval.start()))continue;
                gates.tracker(source,new WorkSourceDelivery(source.repositoryId(),source.id(),null,0,source.scm().providerType(),source.forgeOrigin(),
                        source.repository(),"poll:"+activity.id(),new WorkSourceSignal(source.scope(),item.issue(),null,activity)),interval);
            }
            cursor=result.nextCursor();if(cursor==null)return;
            if(!seen.add(cursor))throw new WorkSourceException("Tracker activity pagination did not progress");
        }
        throw new WorkSourceException("Tracker activity pagination exceeded its bound");
    }
    record Interval(UUID token, Instant start) {
        // Called after lockItem. Serialize with interval changes made by independent run/delivery writers.
        boolean current(Connection c,String id) throws SQLException {
            try(var ps=c.prepareStatement("SELECT id FROM work_item WHERE id=? FOR NO KEY UPDATE")) {
                ps.setString(1,id);
                try(var rows=ps.executeQuery()){if(!rows.next())return false;}
            }
            try(var ps=c.prepareStatement("SELECT 1 FROM work_activity_interval WHERE work_item_id=? AND token=?")) {
                ps.setString(1,id);ps.setObject(2,token);
                try(var rows=ps.executeQuery()){return rows.next();}
            }
        }
    }

    private Interval interval(String id,List<EventEnvelope> history) {
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("""
                SELECT i.token,i.started_at,i.legacy_revision FROM work_item w
                JOIN work_activity_interval i ON i.work_item_id=w.id WHERE w.id=? AND w.revision=?
                """)) {
            ps.setString(1,id);ps.setLong(2,history.getLast().sequence()+1);
            try(var rows=ps.executeQuery()){
                if(!rows.next())return null;
                Instant start=rows.getTimestamp(2).toInstant();
                int legacy=rows.getInt(3);
                if(legacy>0) {
                    Instant prior=intervalStart(history.subList(0,legacy));
                    if(prior.isBefore(start))start=prior;
                }
                return new Interval(rows.getObject(1,UUID.class),start);
            }
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }

    // Only for intervals already open at migration. Later policy events cannot move this cutoff.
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
