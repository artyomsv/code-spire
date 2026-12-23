package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.attention.AttentionBroadcaster;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A refused key is on the attention panel while it is in use, so a change of its use reaches the panel at once. */
class HarnessCredentialAttentionTest {

    private static final String ID = UUID.randomUUID().toString();

    private final HarnessCredentialResource resource = new HarnessCredentialResource();
    private boolean found = true;
    private HarnessCredentialPool.Deletion deletion = HarnessCredentialPool.Deletion.DELETED;
    private int refreshes;

    @BeforeEach
    void fakes() {
        resource.pool = new HarnessCredentialPool() {
            @Override
            public boolean remove(UUID id) {
                return found;
            }

            @Override
            public boolean enable(UUID id) {
                return found;
            }

            @Override
            public boolean clearRejection(UUID id) {
                return found;
            }

            @Override
            public Deletion delete(UUID id) {
                return deletion;
            }
        };
        resource.attention = new AttentionBroadcaster() {
            @Override
            public void refresh() {
                refreshes++;
            }
        };
    }

    @Test
    void eachChangeOfAKeysUseRefreshesThePanel() {
        resource.disable(ID);
        assertEquals(1, refreshes, "switched off");
        resource.enable(ID);
        assertEquals(2, refreshes, "switched on");
        resource.clearRejection(ID);
        assertEquals(3, refreshes, "refusal cleared");
        resource.delete(ID);
        assertEquals(4, refreshes, "deleted");
    }

    @Test
    void aRefusedRequestChangesNothingToShow() {
        found = false;
        deletion = HarnessCredentialPool.Deletion.STILL_ON;

        assertThrows(NotFoundException.class, () -> resource.disable(ID));
        assertThrows(NotFoundException.class, () -> resource.enable(ID));
        assertThrows(NotFoundException.class, () -> resource.clearRejection(ID));
        assertThrows(ClientErrorException.class, () -> resource.delete(ID));

        assertEquals(0, refreshes);
    }
}
