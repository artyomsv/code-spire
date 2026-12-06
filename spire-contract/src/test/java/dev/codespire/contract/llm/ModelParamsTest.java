package dev.codespire.contract.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelParamsTest {

    @Test
    void fourArgDoesNotCache() {
        ModelParams params = new ModelParams("TEST-model", 0.2, 512, ModelParamProfile.legacyDefault());

        assertFalse(params.cacheSharedPrefix());
        assertFalse(new ModelParams("TEST-model", 0.2, 512).cacheSharedPrefix());
    }

    @Test
    void withCacheSharedPrefixKeepsEveryOtherComponent() {
        ModelParams params = new ModelParams("TEST-model", 0.2, 512, ModelParamProfile.legacyDefault());
        ModelParams cached = params.withCacheSharedPrefix(true);

        assertTrue(cached.cacheSharedPrefix());
        assertEquals(params, cached.withCacheSharedPrefix(false));
    }
}
