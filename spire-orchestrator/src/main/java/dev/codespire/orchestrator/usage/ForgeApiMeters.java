package dev.codespire.orchestrator.usage;

import dev.codespire.http.usage.ForgeApiCounters;
import dev.codespire.http.usage.ForgeApiMeter;
import dev.codespire.http.usage.ForgeApiSources;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.UUID;

/**
 * The meter a forge client of this orchestrator reports to, by whose requests it sends. One place, so the classes
 * that build clients hold one collaborator and no source strings.
 */
@ApplicationScoped
public class ForgeApiMeters {

    /** Counts nothing: what a class built by hand in a test holds until the test gives it counters. */
    public static final ForgeApiMeters NONE = new ForgeApiMeters();

    @Inject
    ForgeApiCounters counters;

    public static ForgeApiMeters of(ForgeApiCounters counters) {
        ForgeApiMeters meters = new ForgeApiMeters();
        meters.counters = counters;
        return meters;
    }

    /** Requests sent with an SCM account's token; an account with no bot id yet is unidentified. */
    public ForgeApiMeter scm(String baseUrl, String botAccountId) {
        return new ForgeApiMeter(counters, ForgeApiSources.scm(baseUrl, botAccountId));
    }

    /** Requests sent with a context provider's key. */
    public ForgeApiMeter context(String baseUrl, UUID providerId) {
        return new ForgeApiMeter(counters,
                ForgeApiSources.context(baseUrl, providerId == null ? null : providerId.toString()));
    }

    /** Requests sent before an account or a provider is saved: they belong to no known account. */
    public ForgeApiMeter unidentified(String baseUrl) {
        return new ForgeApiMeter(counters, ForgeApiSources.unidentified(baseUrl));
    }
}
