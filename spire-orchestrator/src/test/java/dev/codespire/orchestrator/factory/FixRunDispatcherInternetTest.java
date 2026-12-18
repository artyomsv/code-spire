package dev.codespire.orchestrator.factory;

import dev.codespire.contract.work.AgentInternet;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A fix has no approval, so it runs under the repository's internet setting of the moment it is dispatched. */
class FixRunDispatcherInternetTest extends FixRunDispatcherFixture {

    @Test
    void aFixCarriesTheRepositorysInternetSetting() {
        internet = new AgentInternet(AgentInternet.Mode.OPEN, List.of());

        dispatch();

        assertEquals(internet, launched.getFirst().agentInternet());
    }

    @Test
    void withNoSettingItCarriesNone() {
        dispatch();

        assertNull(launched.getFirst().agentInternet());
    }
}
