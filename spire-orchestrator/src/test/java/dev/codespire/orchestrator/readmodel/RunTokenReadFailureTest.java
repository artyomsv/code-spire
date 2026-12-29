package dev.codespire.orchestrator.readmodel;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** A run token that cannot be read is not "no token": such a post would count as the current run's (artyomsv/code-spire#783). */
class RunTokenReadFailureTest {

    @Test
    void aFailedReadFailsTheStep() {
        ReviewProjection projection = new ReviewProjection();
        projection.dataSource = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, arguments) -> {
                    throw new SQLException("TEST no connection");
                });

        assertThrows(IllegalStateException.class, () -> projection.runTokenOf("TEST-review"));
    }
}
