package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.objectstore.ObjectStoreException;
import dev.codespire.objectstore.StoreFault;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Objects of released builds are deleted, and one that cannot be deleted stays owed. */
class HeldObjectSweepTest {
    private static final UUID FIRST = new UUID(0, 1);
    private static final UUID SECOND = new UUID(0, 2);

    private final List<HeldObjects.Owed> owed = new ArrayList<>();
    private final Map<UUID, StoreFault> faults = new HashMap<>();
    private final List<String> tried = new ArrayList<>();
    private final List<String> deleted = new ArrayList<>();
    private boolean isReadable = true;
    private final HeldObjectSweep sweep = new HeldObjectSweep();

    @BeforeEach
    void wire() {
        sweep.objects = new HeldObjects() {
            @Override List<Owed> owedDeletes() {
                if (!isReadable) {
                    throw new IllegalStateException("TEST no database");
                }
                return owed;
            }

            @Override void deleted(String runId) {
                deleted.add(runId);
            }
        };
        sweep.calls = new BuildStoreCalls() {
            @Override void delete(UUID storeId, String name) {
                tried.add(name);
                if (faults.containsKey(storeId)) {
                    throw new ObjectStoreException(faults.get(storeId));
                }
            }
        };
        owed.addAll(List.of(new HeldObjects.Owed("TEST-1", FIRST, "TEST-a"), new HeldObjects.Owed("TEST-2", FIRST, "TEST-b"),
                new HeldObjects.Owed("TEST-3", SECOND, "TEST-c")));
    }

    @Test
    void whatWasDeletedIsRecorded() {
        sweep.sweep();

        assertEquals(List.of("TEST-1", "TEST-2", "TEST-3"), deleted);
    }

    /** One silent store must not take a time limit for each of its objects, nor hold up the other store. */
    @Test
    void aSilentStoreIsAskedOnceInAPass() {
        faults.put(FIRST, StoreFault.UNREACHABLE);

        sweep.sweep();

        assertEquals(List.of("TEST-a", "TEST-c"), tried);
        assertEquals(List.of("TEST-3"), deleted);
    }

    @Test
    void aRefusedDeleteStaysOwedAndTheNextObjectIsTried() {
        faults.put(FIRST, StoreFault.ACCESS_DENIED);

        sweep.sweep();

        assertEquals(List.of("TEST-a", "TEST-b", "TEST-c"), tried);
        assertEquals(List.of("TEST-3"), deleted);
    }

    @Test
    void aSweepWithoutADatabaseEndsQuietly() {
        isReadable = false;

        assertDoesNotThrow(sweep::sweep);
    }
}
