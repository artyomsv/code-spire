package dev.codespire.orchestrator.operator;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A marker that cannot be read is null, never the empty marker: the dashboard treats empty as a fresh
 * operator and overwrites it with the newest release, which would hide every release they missed.
 */
class OperatorDirectoryChangelogSeenTest {

    @Test
    void anUnreadableMarkerIsNullNotEmpty() {
        OperatorDirectory directory = new OperatorDirectory();
        directory.dataSource = (DataSource) Proxy.newProxyInstance(
                DataSource.class.getClassLoader(), new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    throw new SQLException("TEST pool exhausted");
                });

        assertNull(directory.changelogSeen("TEST-SUBJECT"));
    }

    @Test
    void aBlankSubjectHasNoMarker() {
        assertEquals("", new OperatorDirectory().changelogSeen(" "));
    }
}
