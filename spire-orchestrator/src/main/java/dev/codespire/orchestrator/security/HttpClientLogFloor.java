package dev.codespire.orchestrator.security;

import io.quarkus.runtime.StartupEvent;
import io.quarkus.runtime.logging.LogRuntimeConfig;
import io.smallrye.config.SmallRyeConfig;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.interceptor.Interceptor;
import org.eclipse.microprofile.config.ConfigProvider;
import org.jboss.logmanager.Level;
import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.Logger;

/**
 * Keeps Apache HttpClient at INFO or above, whatever level the settings have. Below INFO it prints each header, each byte and
 * each address with its query, so the login of an image registry, its tokens and signed links.
 *
 * <p>{@code quarkus.log.category."org.apache.hc".min-level} is not enough. Quarkus fixes only the min-levels that were there
 * when the app was built, so an operator could give a lower one to a category below it.
 *
 * <p>It acts once, at the start. The dev console of Quarkus ({@code quarkusDev}) can lower a level after that, and then the
 * log does hold logins. The packaged app has no such console.
 *
 * <p>The run worker has a copy of it. Change both.
 */
@ApplicationScoped
public class HttpClientLogFloor {

    private static final String LIBRARY = "org.apache.hc";

    /** Before anything in this app makes a call. */
    void onStart(@Observes @Priority(Interceptor.Priority.PLATFORM_BEFORE) StartupEvent started) {
        LogContext loggers = LogContext.getLogContext();
        raise(loggers.getLogger(LIBRARY));
        // From the settings, because the log manager does not list a logger that nobody holds, and still keeps its level.
        ConfigProvider.getConfig().unwrap(SmallRyeConfig.class).getConfigMapping(LogRuntimeConfig.class)
                .categories().keySet().stream()
                .filter(category -> category.startsWith(LIBRARY + "."))
                .forEach(category -> raise(loggers.getLogger(category)));
    }

    private static void raise(Logger logger) {
        if (logger.getEffectiveLevel() < Level.INFO.intValue()) {
            logger.setLevel(Level.INFO);
        }
    }
}
