package dev.codespire.runworker;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.ImageDescription;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

/** What a launcher test on a real cluster replaces: the clone, which needs a forge, and the registry. */
final class KindLaunchFixture {

    static final String UNIT_IMAGE = "spire-test-unit:TEST";

    static final String MODEL_PROXY_IMAGE = "spire-model-proxy:TEST";

    /** A forge that does not exist. */
    static final String REMOTE_URI = "https://test-forge.example/TEST-owner/app.git";

    private KindLaunchFixture() {
    }

    /** Asks the fetch proxy to close, as the real clone does as its last act; the unit does not start without it. */
    static ContainerSpec closingTheFetch(ContainerSpec init) {
        String close = "nc -w 2 " + RunUnitSpec.FETCH_PROXY_ALIAS + " " + RunUnitSpec.FETCH_CLOSE_PORT + " </dev/null";
        return new ContainerSpec(UNIT_IMAGE, List.of(close), init.environment(), init.mounts(), List.of("/bin/sh", "-c"));
    }

    /** The test images are loaded into the node and are in no registry, so the launcher's image question is answered here. */
    static RunRuntime holdingItsImages(RunRuntime arm) {
        Class<?> asked = arm instanceof PublicationRuntime ? PublicationRuntime.class : RunRuntime.class;
        return (RunRuntime) Proxy.newProxyInstance(KindLaunchFixture.class.getClassLoader(),
                new Class<?>[] {asked}, (proxy, method, arguments) -> answer(arm, method, arguments));
    }

    /** Answers the image question itself and passes every other call to the arm, with the arm's own exception. */
    private static Object answer(RunRuntime arm, Method method, Object[] arguments) throws Throwable {
        if (method.getName().equals("describeImage")) {
            return new ImageDescription((String) arguments[0], Map.of());
        }
        try {
            return method.invoke(arm, arguments);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
