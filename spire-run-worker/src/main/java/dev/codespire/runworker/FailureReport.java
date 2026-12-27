package dev.codespire.runworker;

import dev.codespire.harness.ReportedFailure;
import dev.codespire.runtime.ModelProxyReport;

import java.util.Set;

/** What names a failure beside its cause: the harness's own report, and the vendor's id of the last model request. */
record FailureReport(ReportedFailure harness, String requestId) {

    /** The request id is empty when no model proxy saw one on {@code modelCallPaths}. */
    static FailureReport of(ReportedFailure harness, ModelProxyReport proxy, Set<String> modelCallPaths) {
        return new FailureReport(harness, proxy.lastRequestOn(modelCallPaths).orElse(""));
    }

    boolean isEmpty() {
        return harness.equals(ReportedFailure.NONE) && requestId.isEmpty();
    }
}
