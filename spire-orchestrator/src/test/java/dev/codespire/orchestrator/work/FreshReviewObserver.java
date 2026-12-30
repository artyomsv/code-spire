package dev.codespire.orchestrator.work;

import io.quarkus.arc.ClientProxy;

/** Review observers wired by hand, with the real stores and provider adapters. */
final class FreshReviewObserver {
    private FreshReviewObserver() {}

    /** A restarted observer: its process caches are empty. */
    static WorkReview of(WorkReview observer) {
        var original = ClientProxy.unwrap(observer);
        var fresh = new WorkReview();
        fresh.dataSource = original.dataSource;
        fresh.store = original.store;
        fresh.transitions = original.transitions;
        fresh.landTransitions = original.landTransitions;
        fresh.sources = original.sources;
        fresh.policies = original.policies;
        fresh.reviews = original.reviews;
        fresh.accounts = original.accounts;
        fresh.clients = original.clients;
        fresh.requests = original.requests;
        fresh.continued = original.continued;
        fresh.reviewFixes = original.reviewFixes;
        fresh.fixFindings = original.fixFindings;
        fresh.fixRows = original.fixRows;
        fresh.rounds = original.rounds;
        fresh.lifecycle = original.lifecycle;
        fresh.statuses = original.statuses;
        fresh.checkRepairs = original.checkRepairs;
        fresh.checkQueue = original.checkQueue;
        fresh.checks = original.checks;
        return fresh;
    }

    /** The real repairs with another reader of the failed checks. */
    static WorkReviewCheckRepairs reading(WorkReviewCheckRepairs checkRepairs, WorkReviewChecks checks) {
        var original = ClientProxy.unwrap(checkRepairs);
        var repairs = new WorkReviewCheckRepairs();
        repairs.findings = original.findings;
        repairs.store = original.store;
        repairs.transitions = original.transitions;
        repairs.sources = original.sources;
        repairs.statuses = original.statuses;
        repairs.reviewFixes = original.reviewFixes;
        repairs.models = original.models;
        repairs.checks = checks;
        repairs.reruns = original.reruns;
        repairs.revival = original.revival;
        repairs.rounds = original.rounds;
        repairs.lifecycle = original.lifecycle;
        repairs.gate = original.gate;
        return repairs;
    }
}
