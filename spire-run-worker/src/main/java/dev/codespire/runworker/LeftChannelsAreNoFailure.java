package dev.codespire.runworker;

import io.quarkus.smallrye.reactivemessaging.runtime.HealthCenterFilter;
import io.quarkus.smallrye.reactivemessaging.runtime.SmallRyeReactiveMessagingRecorder.SmallRyeReactiveMessagingContext;
import io.smallrye.reactive.messaging.health.HealthReport;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import java.util.List;

/**
 * Takes the channels that a drain left out of this worker's liveness. The library can take the close of a channel for a
 * failure of it, and keeps that for good ({@link RunChannels}). In a pod the probe would then restart the worker, with the
 * runs that the drain waits for.
 *
 * <p>A channel that failed before the drain left it is no case for this: such a worker is not live, and does not drain. The
 * library has the failure twice, under the name of the channel and under that of the method that reads it. It has no
 * public way to take one back; this is the hook that Quarkus uses for its own health settings.
 */
@Interceptor
@HealthCenterFilter
@Priority(Interceptor.Priority.LIBRARY_BEFORE)
public class LeftChannelsAreNoFailure {

    /** How the library names the failure of a method, before the class and the method. */
    static final String OF_A_METHOD = "application-";

    @Inject
    RunChannels channels;

    @Inject
    SmallRyeReactiveMessagingContext messaging;

    @AroundInvoke
    Object withoutThem(InvocationContext call) throws Exception {
        Object answer = call.proceed();
        if (!"getLiveness".equals(call.getMethod().getName()) || !(answer instanceof HealthReport report)) {
            return answer;
        }
        HealthReport.HealthReportBuilder kept = HealthReport.builder();
        report.getChannels().stream().filter(channel -> !isLeft(channel.getChannel())).forEach(kept::add);
        return kept.build();
    }

    private boolean isLeft(String name) {
        return channels.hasLeft(name) || messaging.getMediatorConfigurations().stream()
                .filter(method -> name.equals(OF_A_METHOD + method.methodAsString()))
                .anyMatch(method -> readsOnlyWhatIsLeft(method.getIncoming()));
    }

    private boolean readsOnlyWhatIsLeft(List<String> incoming) {
        return !incoming.isEmpty() && incoming.stream().allMatch(channels::hasLeft);
    }
}
