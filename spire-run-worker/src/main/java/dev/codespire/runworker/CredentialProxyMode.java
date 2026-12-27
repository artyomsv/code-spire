package dev.codespire.runworker;

/**
 * Which run units hold their model credential in a model proxy rather than in the agent (harness reviews step 3,
 * {@code spire.run.credential-proxy.mode}). A proxied unit needs an egress network, so with
 * {@code spire.run.egress.mode=off} no unit is proxied whatever this says ({@link ModelProxyImageCheck} warns).
 *
 * <p>A unit that is not proxied runs only when a subscription seat pays for it. An API key never sits in an agent: the
 * run is refused ({@link RunUnitBuilder#PROXY_REQUIRED}).
 */
public enum CredentialProxyMode {

    /** No unit is proxied: a seat's agent holds its credential, and every run on an API key is refused. */
    OFF,

    /** Units built for a harness review are proxied; any other run on an API key is refused. */
    REVIEWS,

    /** Every unit is proxied, factory builds included (the default). */
    ALL;

    /** Whether a harness review's unit is proxied under this mode, before the egress mode and the harness say. */
    boolean proxiesReviewUnits() {
        return this != OFF;
    }

    /** Whether any other unit (a factory build or draft) is proxied under this mode, likewise. */
    boolean proxiesBuildUnits() {
        return this == ALL;
    }
}
