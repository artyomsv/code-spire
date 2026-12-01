package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class SignInNamesTest {

    private static final Pattern LEGAL = Pattern.compile("[a-z0-9]([-a-z0-9]*[a-z0-9])?");
    private static final String ID = SignInPodTest.UNIT_ID;

    @Test
    void theNameIsLegalAndAtMostSixtyThreeCharactersForAnyId() {
        for (String unitId : List.of("0f8fad5b-d9cb-469f-a165-70867728950e", "T".repeat(200), ID)) {
            String name = SignInNames.pod(unitId);
            assertTrue(name.length() <= 63, name);
            assertTrue(LEGAL.matcher(name).matches(), name);
            assertTrue(LEGAL.matcher(SignInNames.labels(unitId).get(SignInNames.SIGN_IN_LABEL)).matches());
        }
    }

    @Test
    void twoIdsThatDifferInOneCharacterGetDifferentNames() {
        assertNotEquals(SignInNames.pod(ID), SignInNames.pod(ID.replace(":1", ":2")));
        assertNotEquals(SignInNames.pod(ID), SignInNames.pod(ID.replace("TEST-owner", "TEST-Owner")));
    }

    @Test
    void theLabelIsTheDigestAndTheAnnotationIsTheId() {
        assertEquals(Map.of(SignInNames.SIGN_IN_LABEL, UnitNames.digest(ID), UnitNames.ROLE_LABEL, "sign-in"),
                SignInNames.labels(ID));
        assertEquals("signin-" + UnitNames.digest(ID), SignInNames.pod(ID));
        assertEquals(Map.of(SignInNames.ID_ANNOTATION, ID), SignInPodTest.pod().getMetadata().getAnnotations());
        assertEquals(SignInNames.labels(ID), SignInPodTest.pod().getMetadata().getLabels());
        assertTrue(SignInPodTest.pod().getMetadata().getLabels().get(UnitNames.UNIT_LABEL) == null,
                "a sign-in pod is no run unit: no run unit's policy may select it");
    }
}
