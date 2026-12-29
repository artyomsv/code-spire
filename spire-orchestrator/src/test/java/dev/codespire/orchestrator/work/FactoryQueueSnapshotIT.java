package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.eventstore.JdbcEventStore;
import dev.codespire.orchestrator.factory.WorkItemCostReader;
import dev.codespire.orchestrator.readmodel.ReadSnapshot;
import dev.codespire.orchestrator.web.PageParams;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What one answer says is of one moment, also when work is sent or a worker goes silent between two of its reads. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryQueueSnapshotIT extends FactoryQueueFixture {

    private interface Change {
        void make() throws SQLException;
    }

    @Inject ReadSnapshot snapshots;
    @Inject WorkItemListQuery pages;
    @Inject WorkItemCostReader costs;
    @Inject JdbcEventStore log;

    /** The real reads. After the counts, and before anything else is read, {@code change} is committed by another transaction. */
    private FactoryQueueView viewWith(Change change) {
        FactorySlots counted = new FactorySlots() {
            @Override
            public Usage usage(Connection c) throws SQLException {
                Usage usage = super.usage(c);
                change.make();
                return usage;
            }
        };
        counted.holdLimit = factorySlots.holdLimit();
        FactoryQueueView view = new FactoryQueueView();
        view.snapshots = snapshots;
        view.slots = counted;
        return view;
    }

    private void send(String id) {
        assertTrue(builds.dispatch(EffectDrain.turn(attempt(id))));
    }

    @Test
    void aRowSentAfterTheCountsStillHasItsTurnInTheLine() throws Exception {
        workerWithSlots(1);
        buildsWait(2);

        Map<String, FactoryQueueView.Place> places = viewWith(() -> send(items.get(0))).find().shown().places();

        assertEquals(Map.of(items.get(1), new FactoryQueueView.Place(2, 2, "waiting_for_slot")), places);
    }

    @Test
    void theWorkersAreTheOnesThatTheSlotsAreTheSumOf() throws Exception {
        workerWithSlots(1);
        FactoryQueueResource resource = new FactoryQueueResource();
        resource.snapshots = snapshots;
        resource.queue = viewWith(() -> executeWith("UPDATE run_worker SET seen_at=now()-interval '91 seconds'"));

        FactoryQueueResource.View view = resource.get();

        assertNotEquals(0L, view.slots());
        assertEquals(List.of(view.slots()), view.workers().stream().map(worker -> (long) worker.slots()).toList());
    }

    /** No work can be sent to a worker without a partition while another one has some, so its slots are no slots. */
    @Test
    void aWorkerWhoseSlotsAreNotCountedIsNotListed() throws Exception {
        workerWithSlots(1);
        executeWith("UPDATE run_worker SET partitions='{0}'");
        executeWith("INSERT INTO run_worker(worker_id,arm,build_slots,sequence,seen_at,partitions) VALUES"
                + " ('TEST-no-partition','DOCKER',4,1,now(),'{}'),('TEST-drains','DOCKER',0,1,now(),'{}')");
        FactoryQueueResource resource = new FactoryQueueResource();
        resource.snapshots = snapshots;
        resource.queue = viewWith(() -> { });

        FactoryQueueResource.View view = resource.get();

        assertEquals(List.of(view.slots()), view.workers().stream().map(worker -> (long) worker.slots()).toList());
    }

    /** One answer never says that a build is sent and that it waits. */
    @Test
    void anItemHasThePlaceAndTheBuildsOfOneMoment() throws Exception {
        workerWithSlots(1);
        buildsWait(2);
        String second = items.get(1);
        int events = store.history(second).size();
        WorkItemSnapshot snapshot = new WorkItemSnapshot();
        snapshot.snapshots = snapshots;
        snapshot.queue = viewWith(() -> send(second));
        snapshot.items = pages;
        snapshot.log = log;
        snapshot.costs = costs;
        snapshot.titles = titles;

        var moment = snapshot.page(new WorkItemSnapshot.Query(PageParams.parse(null, null), null, repository.toString(), null));

        assertEquals(new FactoryQueueView.Place(2, 2, "waiting_for_slot"), moment.places().get(second));
        WorkItemSnapshot.Facts facts = moment.read().items().stream().filter(item -> second.equals(item.id())).findFirst().orElseThrow();
        assertEquals(List.of("pending"), facts.builds().stream().map(WorkItemResource.Build::state).toList());
        assertEquals(WorkItemCostReader.Costs.EMPTY, facts.costs());
        assertEquals(events - 1, facts.events().getLast().sequence());
        assertNotEquals("pending", effect("work_run_effect", attempt(second)));
    }
}
