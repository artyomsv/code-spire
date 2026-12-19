package dev.codespire.orchestrator.usage;

import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * How many requests each account of the deployment sent to a forge API in one period, by request type, and what the
 * forge last said about each account's rate limit. Every limit number is the forge's own; none is assumed here. The
 * answer holds no token, repository, branch or path.
 */
@Path("/api/usage/forge-api")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({"spire-viewer", "spire-admin"})
public class ForgeApiUsageResource {

    static final String UNKNOWN_PERIOD = "Unknown period; use one of 24h, 7d, 30d or 90d";

    private static final Map<String, Duration> PERIODS = Map.of("24h", Duration.ofHours(24),
            "7d", Duration.ofDays(7), "30d", Duration.ofDays(30), "90d", Duration.ofDays(90));

    @Inject
    ForgeApiUsageStore store;

    @Inject
    ForgeApiSourceLabels labels;

    /**
     * One rate-limit bucket of one account. {@code used} and {@code remaining} are null when the bucket's reset time
     * has passed with no request since: the old numbers are no longer true, and the forge has not sent new ones.
     */
    public record Bucket(String resource, long limit, Long used, Long remaining, Instant resetAt, Instant observedAt,
                         boolean stale) {
    }

    public record Account(String source, String label, String kind, List<String> accountIds, List<Bucket> buckets,
                          long calls, long limitedCalls) {
    }

    public record RequestType(String method, String pathTemplate, Map<String, Long> callsBySource,
                              long limitedCalls) {
    }

    public record ForgeApiUsage(Instant asOf, String period, List<Account> accounts,
                                List<RequestType> requestTypes) {
    }

    @GET
    public ForgeApiUsage read(@QueryParam("period") @DefaultValue("24h") String period) {
        Duration length = PERIODS.get(period);
        if (length == null) {
            throw new BadRequestException(Response.status(Response.Status.BAD_REQUEST).entity(UNKNOWN_PERIOD)
                    .type(MediaType.TEXT_PLAIN).build());
        }
        Instant now = Instant.now();
        Stored stored = new Stored(now, store.usageSince(now.minus(length)), store.limits());
        return stored.answer(period, labels.directory());
    }

    /** The rows read for one answer, and when. Pure, so the answer is tested with no database. */
    record Stored(Instant now, List<ForgeApiUsageStore.UsageRow> usage, List<ForgeApiUsageStore.LimitRow> limits) {

        ForgeApiUsage answer(String period, ForgeApiSourceLabels.Directory directory) {
            TreeSet<String> sources = new TreeSet<>();
            usage.forEach(row -> sources.add(row.source()));
            limits.forEach(row -> sources.add(row.source()));
            List<Account> accounts = new ArrayList<>();
            for (String source : sources) {
                accounts.add(account(source, directory.ownerOf(source)));
            }
            accounts.sort(Comparator.comparing(Account::label).thenComparing(Account::source));
            return new ForgeApiUsage(now, period, accounts, requestTypes(usage));
        }

        private Account account(String source, ForgeApiSourceLabels.Owner owner) {
            List<ForgeApiUsageStore.UsageRow> own = usage.stream().filter(row -> row.source().equals(source)).toList();
            List<Bucket> buckets = limits.stream().filter(row -> row.source().equals(source))
                    .map(row -> bucket(now, row)).toList();
            return new Account(source, owner.label(), owner.kind(), owner.accountIds(), buckets,
                    own.stream().mapToLong(ForgeApiUsageStore.UsageRow::calls).sum(),
                    own.stream().mapToLong(ForgeApiUsageStore.UsageRow::limitedCalls).sum());
        }
    }

    private static Bucket bucket(Instant now, ForgeApiUsageStore.LimitRow row) {
        boolean stale = !row.resetAt().isAfter(now);
        return new Bucket(row.resource(), row.limit(), stale ? null : row.used(), stale ? null : row.remaining(),
                row.resetAt(), row.observedAt(), stale);
    }

    private record TypeKey(String method, String pathTemplate) {
    }

    private static List<RequestType> requestTypes(List<ForgeApiUsageStore.UsageRow> usage) {
        Map<TypeKey, Map<String, Long>> calls = new LinkedHashMap<>();
        Map<TypeKey, Long> limited = new LinkedHashMap<>();
        for (ForgeApiUsageStore.UsageRow row : usage) {
            TypeKey key = new TypeKey(row.method(), row.pathTemplate());
            calls.computeIfAbsent(key, unused -> new TreeMap<>()).merge(row.source(), row.calls(), Long::sum);
            limited.merge(key, row.limitedCalls(), Long::sum);
        }
        List<RequestType> types = new ArrayList<>();
        calls.forEach((key, bySource) -> types.add(
                new RequestType(key.method(), key.pathTemplate(), bySource, limited.get(key))));
        types.sort(Comparator.comparingLong(ForgeApiUsageResource::total).reversed()
                .thenComparing(RequestType::pathTemplate).thenComparing(RequestType::method));
        return types;
    }

    private static long total(RequestType type) {
        return type.callsBySource().values().stream().mapToLong(Long::longValue).sum();
    }
}
