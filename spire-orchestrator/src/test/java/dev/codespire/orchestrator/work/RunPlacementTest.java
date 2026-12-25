package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.orchestrator.factory.RunTarget;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/** A run that no worker can be chosen for. {@link FactoryQueueManualRunIT} has the choice itself. */
class RunPlacementTest {

    @Test
    void aFaultOfTheDatabaseSendsTheRunByItsKeyAndDoesNotStopIt() {
        for (Exception fault : List.of(new SQLException("TEST-fault"), new IllegalStateException("TEST-fault"))) {
            RunPlacement placement = new RunPlacement();
            placement.topic = TestTopics.of(1);
            placement.dataSource = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                    new Class<?>[] {DataSource.class}, (proxy, method, given) -> {
                        throw fault;
                    });

            assertEquals(RunTarget.BY_KEY, placement.place("TEST-run"));
        }
    }
}
