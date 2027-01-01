package dev.codespire.imagestore;

import dev.codespire.contract.work.ToolBlock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegistryAddressTest {

    private static final String DIGEST = "sha256:" + "0".repeat(64);

    @ParameterizedTest
    @CsvSource({
            "registry.test, team/images, registry.test/team/images/spire-check@",
            "Registry.TEST:5000, '', registry.test:5000/spire-check@",
            "10.0.0.1:5000, team, 10.0.0.1:5000/team/spire-check@",
            "registry.test:443, team, registry.test:443/team/spire-check@",
            "Docker.io:443, team, docker.io/team/spire-check@",
    })
    void anAcceptedAddressGivesANameThatCanBePulled(String host, String prefix, String expected) {
        String name = RegistryAddress.of(host, prefix).reference("spire-check", DIGEST);

        assertEquals(expected + DIGEST, name);
        assertTrue(ToolBlock.isPinned(name));
    }

    @ParameterizedTest
    @CsvSource({
            "docker.io, '', true",
            "index.docker.io, '', true",
            "registry-1.docker.io, '', true",
            "docker.io:443, '', true",
            "docker.io, team, false",
            "registry.test, '', false",
    })
    void onlyDockerHubNeedsAnAccountInThePath(String host, String prefix, boolean isLacking) {
        assertEquals(isLacking, RegistryAddress.of(host, prefix).lacksAnAccount());
    }

    @ParameterizedTest
    @CsvSource({
            "https://registry.test, team",
            "registry.test/team, ''",
            "TEST-user@registry.test, team",
            "registry, team",
            "registry.test:70000, team",
            "registry.test:0, team",
            "registry.1a, team",
            "'', team",
            "registry.test, /team",
            "registry.test, team/",
            "registry.test, Team",
            "registry.test, ../team",
            "registry.test, team?x=1",
            "registry.test, team:tag",
    })
    void anythingElseIsRefusedWithoutBeingNamed(String host, String prefix) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> RegistryAddress.of(host, prefix));

        assertFalse(refused.getMessage().contains("registry."), refused.getMessage());
    }

    /** 255 characters for the whole name, with "/spire-check" at its end. */
    @Test
    void aPathThatLeavesNoRoomForTheImageIsRefused() {
        String longest = "a".repeat(255 - "registry.test/".length() - "/spire-check".length());

        assertEquals(255, RegistryAddress.of("registry.test", longest).reference("spire-check", "").length() - 1);
        assertThrows(IllegalArgumentException.class, () -> RegistryAddress.of("registry.test", longest + "a"));
    }

    @Test
    void neitherAnAddressNorALoginIsInALogLine() {
        RegistryAddress address = RegistryAddress.of("registry.test", "team");
        String said = address + " " + new RegistryLogin(address, "TEST-user", "TEST-SECRET-NOT-REAL");

        assertEquals("RegistryAddress[hidden] RegistryLogin[hidden]", said);
    }
}
