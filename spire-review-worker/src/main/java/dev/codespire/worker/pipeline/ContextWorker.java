package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.GatherContext;
import dev.codespire.contract.event.IntegrationEvent.ContextAssembled;
import dev.codespire.contract.event.IntegrationEvent.ContextContributed;
import dev.codespire.contract.event.IntegrationEvent.ContextRequested;
import dev.codespire.contract.port.BlobStore;
import dev.codespire.contract.port.ContextProvider;
import dev.codespire.contract.port.ContextResolutionSource;
import dev.codespire.contract.port.FirstLevelOnly;
import dev.codespire.contract.review.AssembledContext;
import dev.codespire.contract.review.ContextContribution;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.ContextResolutionCounts;
import dev.codespire.contract.review.ContribStatus;
import dev.codespire.worker.adapters.PostgresBlobStore;
import dev.codespire.worker.adapters.WorkerContextClients;
import dev.codespire.worker.adapters.WorkerContextReferences;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * The context aggregator (CONTRACT §8): resolves the per-command
 * {@link ContextProvider}s, fans out to those that support the request, and
 * collects their contributions under a bounded wall-clock timeout. Whatever
 * arrives is serialized into an {@link AssembledContext} and persisted encrypted
 * to the {@link BlobStore}; its ref is threaded onto {@code GenerateReview}.
 *
 * <p>Worker-local by design: a single worker has no cross-process arrivals to
 * reconcile, so the completeness/timeout policy is an in-process
 * {@code allOf(...).get(timeout)} rather than an event-sourced saga + timer. The
 * ContextRequested / ContextContributed / ContextAssembled events still flow for
 * the dashboard timeline.
 *
 * <p><b>Bounded two-level collection.</b> Level 1 always fans out — it is not gated on the PR
 * carrying any reference at all, because a provider's inputs are not limited to references: the code
 * provider reads {@code codeReferences} and the rules provider reads {@code repoRules}, and a PR with
 * neither a ticket key nor a link must still reach them. What level 1 DOES resolve is the references
 * carried on the command (the Jira keys and links parsed from the PR itself), when there are any. The
 * retrieved text often points further — a Jira ticket that links a Confluence page, or another ticket
 * — so level 2 mines the level-1 item bodies for NEW references and fetches those once, and level 2
 * (unlike level 1) does not run at all when nothing new was discovered. Collection stops there
 * ({@link #MAX_DEPTH}): this is what breaks a jira→confluence→jira→… cycle. A reference already
 * fetched at level 1 (e.g. a Confluence page linked from both the PR and a ticket) is de-duplicated,
 * not re-fetched.
 *
 * <p>A provider whose inputs are entirely carried on the command itself — nothing it could ever
 * discover from level 2's mined references — implements {@link FirstLevelOnly} and is excluded from
 * every level past the first: without that gate, {@code codeReferences} riding unchanged onto every
 * level's request would make the code provider re-run its whole fetch-and-extract pipeline a second
 * time whenever the PR also carries a ticket, inside the same 20s budget.
 */
@ApplicationScoped
public class ContextWorker {

    private static final Logger LOG = Logger.getLogger(ContextWorker.class);
    /** Completeness/timeout budget for one fan-out level (CONTRACT §8, default 20s). */
    private static final long TIMEOUT_SECONDS = 20;
    /** Collection depth cap: level 1 (the PR's refs) + one hop (refs found inside level-1 content). */
    private static final int MAX_DEPTH = 2;
    /** {@link ContextItem#kind()} for a code-context provider's contributions — see {@link #corpusOf}. */
    private static final String CODE_SNIPPET_KIND = ContextItem.CODE_SNIPPET;

    /** Threads in {@link #fanOutExecutor} — enough for every provider a command can carry, and no more. */
    private static final int FAN_OUT_THREADS = 4;

    /**
     * The pool this class schedules its own fan-out work on, kept off {@link
     * java.util.concurrent.ForkJoinPool#commonPool()}.
     *
     * <p>{@code ForkJoinPool.commonPool()}'s parallelism is {@code availableProcessors - 1} — <b>one</b>
     * on a 2-vCPU container. A provider that holds a thread for most of the 20s budget (the code
     * provider gives itself 18s) then runs ahead of its siblings on such a deployment: Jira or the
     * issue providers never start, are recorded {@link ContribStatus#ERROR} at "did not contribute
     * within the budget" through no fault of their own, and the operator sees ticket context
     * intermittently missing on exactly the busiest deployments (M3, PR 63 review). A small dedicated
     * pool decouples the two.
     *
     * <p>Threads are daemon so a pool that outlives its {@link #shutdown} — a unit test constructing
     * this class directly, say — can never hold the JVM open, and are created on demand, so an idle
     * instance costs nothing.
     */
    private final ExecutorService fanOutExecutor = Executors.newFixedThreadPool(FAN_OUT_THREADS,
            daemonThreads("spire-context-fanout-"));

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    @PreDestroy
    void shutdown() {
        fanOutExecutor.shutdownNow();
    }

    @Inject
    WorkerContextClients contextClients;

    /** Extraction and dedup of references — the only place that knows any source's syntax. */
    @Inject
    WorkerContextReferences contextReferences;

    @Inject
    PostgresBlobStore blobStore;

    @Inject
    ResultsEmitter results;

    @Inject
    ObjectMapper mapper;

    public void gatherContext(GatherContext command) {
        List<ContextProvider> providers = contextClients.forCommand(command);

        Set<String> level1 = command.references() == null ? Set.of() : command.references();

        // expectedSources is computed from the PR's own references (level 1) — informational for the timeline.
        ContextRequest probe = request(command, level1, Set.of());
        Set<String> expected = providers.stream().filter(p -> p.supports(probe))
                .map(ContextProvider::source)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        results.emit(new ContextRequested(request(command, level1, expected)));

        // Redelivery guard: a re-delivered GatherContext must not accumulate blobs.
        blobStore.deleteByReview(command.reviewId());

        List<ContextContribution> contributions = collect(command, providers, level1);

        // A provider may contribute at both levels; merge per source into one Contributed event.
        List<ContextItem> items = new ArrayList<>();
        Set<String> seenUris = new LinkedHashSet<>();
        Set<String> contributing = new LinkedHashSet<>();
        for (ContextContribution c : mergeBySource(contributions)) {
            results.emit(new ContextContributed(command.reviewId(), c));
            if (c.status() == ContribStatus.OK && c.items() != null) {
                for (ContextItem item : c.items()) {
                    if (item.uri() == null || seenUris.add(item.uri())) {
                        items.add(item); // de-dup the same page/ticket referenced from two places
                    }
                }
                contributing.add(c.source());
            }
        }
        Set<String> missing = new LinkedHashSet<>(expected);
        missing.removeAll(contributing);

        String contextRef = items.isEmpty() ? null : persist(command.reviewId(), items, contributing, missing);
        results.emit(new ContextAssembled(command.reviewId(), command.prId(), command.commit(),
                contextRef, contributing, missing, command.run()));
    }

    /**
     * The bounded two-level fetch. Level 1 unconditionally fans out to every provider whose
     * {@code supports(request)} passes — including one needing no references at all, such as the code
     * or rules provider — and additionally resolves the PR's own references when it has any. Each
     * subsequent level mines the text retrieved so far for NEW references and resolves those, deduped
     * against everything already requested, and runs only when the previous level actually discovered
     * one. Capped at {@link #MAX_DEPTH} to break reference cycles.
     */
    private List<ContextContribution> collect(GatherContext command, List<ContextProvider> providers,
                                              Set<String> level1) {
        List<ContextContribution> all = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>(contextReferences.normalizeAll(level1));
        Set<String> next = level1;

        for (int level = 1; level <= MAX_DEPTH; level++) {
            // Level 1 always fans out, even when `next` (the PR's own references) is empty: a
            // provider's inputs are not limited to `references` — the code provider reads
            // `codeReferences` and the rules provider reads `repoRules`, both carried on every
            // `request(...)` regardless of `next` — and `supports(request)` below already narrows to
            // the providers that can actually act on what IS present. Level 2+ exists only to chase
            // references DISCOVERED during collection, so an empty `next` there means there is truly
            // nothing further to fetch.
            if (level > 1 && next.isEmpty()) {
                break;
            }
            ContextRequest request = request(command, next, Set.of());
            boolean firstLevel = level == 1;
            List<ContextProvider> supported = providers.stream()
                    .filter(p -> p.supports(request))
                    // A FirstLevelOnly provider (the code provider) has already run at level 1 and
                    // has nothing new to resolve from references discovered since — see I1 in the
                    // rung-1 final review and FirstLevelOnly's own javadoc.
                    .filter(p -> firstLevel || !(p instanceof FirstLevelOnly))
                    .toList();
            List<ContextContribution> round = fanOut(supported, request);
            all.addAll(round);

            if (level == MAX_DEPTH) {
                break; // don't discover a further level we won't fetch
            }
            // Everything RETRIEVED is seen, not just everything requested. An item carries its own
            // address, and the corpus below includes it: without this, a source whose grammar
            // recognises its own item urls (GitHub's and GitLab's do; Jira and Confluence normalize a
            // url down to the key or page id already seen) reads that address as a fresh reference and
            // re-fetches the very item it came from — spending the next level's bounded reference
            // budget on items already in hand.
            seen.addAll(contextReferences.normalizeAll(urisOf(round)));
            // Discover the next level from the text retrieved this round — each extractor mines its
            // own shapes and dedupes in its own normalized form, so nothing here parses anything.
            next = contextReferences.freshReferencesIn(seen, corpusOf(round));
        }
        return all;
    }

    /**
     * Runs every supported provider concurrently and waits up to the timeout. A
     * provider that has not finished (slow API) or completed exceptionally is
     * recorded as an ERROR contribution so the miss is visible on the timeline
     * without aborting the review.
     */
    private List<ContextContribution> fanOut(List<ContextProvider> supported, ContextRequest request) {
        List<CompletableFuture<ContextContribution>> futures = supported.stream()
                .map(p -> contributionFuture(p, request))
                .toList();
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                    .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            LOG.warnf("Context fan-out timed out after %ds for %d provider(s)", TIMEOUT_SECONDS, supported.size());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            // Individual failures are inspected per-future below; nothing to do here.
            LOG.debugf(e, "A context provider completed exceptionally");
        }

        List<ContextContribution> contributions = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            CompletableFuture<ContextContribution> f = futures.get(i);
            String source = supported.get(i).source();
            if (f.isDone() && !f.isCompletedExceptionally()) {
                contributions.add(f.getNow(null));
            } else {
                f.cancel(true);
                LOG.warnf("Context provider %s did not contribute within the budget", source);
                contributions.add(new ContextContribution(source, ContribStatus.ERROR, List.of(), 0));
            }
        }
        return contributions;
    }

    /**
     * {@link ContextProvider#contribute} for every provider, except one that also implements the
     * {@link ContextResolutionSource} capability (today, only the code provider): for those, the worker
     * calls {@link ContextResolutionSource#resolve} directly so it can log the per-invocation
     * {@link ContextResolutionCounts} — extracted / resolved / contributed / droppedForBudget, none of
     * which are readable off the SPI's plain {@link ContextContribution} return type — before handing
     * back the same {@link ContextContribution} {@code contribute} would have returned. Gated on the
     * capability interface, not a concrete provider class, the same way {@code FollowUpWorker} gates on
     * {@code ThreadSource} rather than naming a specific {@code CommentSink} implementation: this method
     * never needs to import a concrete provider.
     *
     * <p>The {@code resolve} path is scheduled on {@link #fanOutExecutor} — see that field for why.
     * The plain {@code contribute} path cannot be: a provider returns an already-scheduled
     * {@link CompletionStage}, so the SPI gives this class no say in where it runs. That asymmetry is
     * the fix rather than a hole in it — the long-running provider is exactly the one reached through
     * {@code resolve}, and moving it off the common pool is what stops it crowding out the short
     * fetches that stay there.
     */
    private CompletableFuture<ContextContribution> contributionFuture(ContextProvider provider,
            ContextRequest request) {
        if (provider instanceof ContextResolutionSource resolutionSource) {
            return CompletableFuture.supplyAsync(() -> resolutionSource.resolve(request), fanOutExecutor)
                    .thenApply(resolution -> {
                        logResolutionCounts(provider.source(), resolution.counts());
                        return resolution.contribution();
                    });
        }
        return provider.contribute(request).toCompletableFuture();
    }

    /**
     * Counts carry no source text — safe to log, unlike a context item's title, body, or path, which
     * may quote retrieved source (e.g. a {@code CODE_SNIPPET}) and must never appear in a log line.
     */
    private void logResolutionCounts(String source, ContextResolutionCounts counts) {
        LOG.infof("Context resolution for %s: extracted=%d resolved=%d contributed=%d droppedForBudget=%d",
                source, counts.extracted(), counts.resolved(), counts.contributed(), counts.droppedForBudget());
    }

    private String persist(String reviewId, List<ContextItem> items,
                           Set<String> contributing, Set<String> missing) {
        AssembledContext assembled = new AssembledContext(null, items, contributing, missing);
        try {
            BlobStore.BlobRef ref = blobStore.put(BlobStore.Kind.CONTEXT, reviewId,
                    mapper.writeValueAsBytes(assembled));
            return ref.key();
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException("Failed to serialize assembled context for " + reviewId, e);
        }
    }

    private static ContextRequest request(GatherContext command, Set<String> references,
                                          Set<String> expected) {
        return new ContextRequest(command.reviewId(), command.repo(), command.prId(), command.commit(),
                references, expected, command.scmType(), command.repoRules(), command.codeReferences())
                .withRuleFiles(command.ruleFiles()).withCiContext(command.ciContext());
    }

    /** The address of every item retrieved this round — already in hand, so never a fresh reference. */
    private static Set<String> urisOf(List<ContextContribution> contributions) {
        Set<String> uris = new LinkedHashSet<>();
        for (ContextContribution c : contributions) {
            if (c.status() == ContribStatus.OK && c.items() != null) {
                for (ContextItem item : c.items()) {
                    if (item.uri() != null && !item.uri().isBlank()) {
                        uris.add(item.uri());
                    }
                }
            }
        }
        return uris;
    }

    /**
     * All retrieved text this round (title + body + uri of OK items) — the corpus the next level
     * mines. {@code CODE_SNIPPET} items are excluded: their body IS source code, so a ticket-shaped
     * string sitting inside a code comment (e.g. {@code // see PROJ-123 for background}) would
     * otherwise be mined as a genuine reference and fetched — turning a source comment into a live
     * context fetch against a system nobody mentioned in the PR. This line reads like an
     * optimization (skip the bulkiest items); it is actually the fix for that hazard.
     *
     * <p>The CI items and the notes on inputs not read are excluded for the same reason (review quality increment
     * 6a, review of PR #493): a check's name, a log line or an alert message is written by the change under review,
     * even on a fork, so a ticket key or a private page link in it must never become a credentialed fetch.
     */
    private static String corpusOf(List<ContextContribution> contributions) {
        StringBuilder sb = new StringBuilder();
        for (ContextContribution c : contributions) {
            if (c.status() == ContribStatus.OK && c.items() != null) {
                for (ContextItem item : c.items()) {
                    if (CODE_SNIPPET_KIND.equals(item.kind()) || ContextItem.ciKind(item)
                            || ContextItem.INPUT_NOT_READ.equals(item.kind())) {
                        continue;
                    }
                    sb.append(item.title()).append('\n').append(item.body()).append('\n');
                    if (item.uri() != null) {
                        sb.append(item.uri()).append('\n');
                    }
                }
            }
        }
        return sb.toString();
    }

    // Dedup across rounds moved to WorkerContextReferences: comparing a reference needs to know its
    // shape (a case-insensitive key, a link that identifies a page), which is the extractor's to know.

    /**
     * Combine a source's contributions across levels into one: items concatenated, latency summed, status OK
     * when anything resolved, else ERROR if any level errored, else EMPTY. Preserves first-seen source order.
     */
    private static List<ContextContribution> mergeBySource(List<ContextContribution> contributions) {
        Map<String, List<ContextContribution>> bySource = new LinkedHashMap<>();
        for (ContextContribution c : contributions) {
            bySource.computeIfAbsent(c.source(), k -> new ArrayList<>()).add(c);
        }
        List<ContextContribution> merged = new ArrayList<>();
        for (Map.Entry<String, List<ContextContribution>> entry : bySource.entrySet()) {
            List<ContextItem> items = new ArrayList<>();
            long latency = 0;
            boolean anyError = false;
            for (ContextContribution c : entry.getValue()) {
                if (c.items() != null) {
                    items.addAll(c.items());
                }
                latency += c.latencyMs();
                anyError |= c.status() == ContribStatus.ERROR;
            }
            ContribStatus status = !items.isEmpty() ? ContribStatus.OK
                    : anyError ? ContribStatus.ERROR : ContribStatus.EMPTY;
            merged.add(new ContextContribution(entry.getKey(), status, items, latency));
        }
        return merged;
    }
}
