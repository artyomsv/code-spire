# GitHub Request Monitoring Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The dashboard shows, per GitHub account, how many API requests the deployment makes, of which type, and
how much of GitHub's rate limit is left.

**Architecture:** Every GitHub client reports each response to an in-memory counter set in its service. Each service
publishes one summary message a minute on `cs.forge-api-usage`. The orchestrator stores the messages in three tables
and serves them from `GET /api/usage/forge-api` to a dashboard block, the Accounts settings rows and two attention
rows.

**Tech Stack:** Java 25, Quarkus 3.38.3 (scheduler, SmallRye Kafka), Postgres (Flyway), React + React Query, vitest,
WireMock.

**Spec:** `docs/superpowers/specs/2026-12-19-github-request-monitoring-design.md`

## Global Constraints

- **No builds, tests or linters on the host.** "Run" in a step means: push the branch and read the named CI job
  (`gh pr checks <n> --watch`; on red, `gh run view <run-id> --log-failed`). CI jobs: `testFast` (plain modules),
  `testServicesRest` and `testServicesDocker` (services), the UI job, `changelog`.
- Three pull requests, one at a time, in the order of the parts below. Open each as a normal (not draft) pull
  request with the first commit that needs CI. After opening or pushing fixes, run
  `node "$HOME/.claude/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>`.
- A request must never fail, wait or change because of the counting. A counting fault is swallowed with one WARN.
- No token, full path, repository name, branch name or query string in a message, a table or a log line.
- No hard-coded limit value. Every limit shown comes from a GitHub header.
- With no observation the screen shows "No requests yet" or "—", never a number.
- `spire-contract` may import only the JDK and `jackson-annotations`. `spire-http` stays free of Quarkus.
- 4-space indentation in Java, 2-space elsewhere. No `var` in Java. `interface` over `type` for object shapes in
  TypeScript. Icons from lucide-react, never emoji.
- Issue and pull request references are always `artyomsv/code-spire#N`. No closing keywords. No AI attribution.
- Each pull request adds one changelog fragment in `changelog.d/` (`added-…` for parts A and B and C).
- Every guard is mutation-checked before the last review round: break the production line, confirm exactly one test
  fails, restore from a scratch copy (not from git).
- Names stay forge-neutral ("forge API"); only GitHub is built.

## Review Focus

1. **A GitHub header that is missing or not a number** (`x-ratelimit-reset: abc`, no `x-ratelimit-resource`): the
   call is still counted and no snapshot is made; nothing throws. → Task 1.
2. **A GitHub Enterprise base URL with a path** (`https://ghe.example/api/v3`): the source's host is `ghe.example`
   and the template starts at `/repos`, never at `/api/v3`. → Tasks 1 and 2.
3. **Two instances whose clocks differ**: an older `observedAt` never replaces a newer snapshot, even when its
   message arrives later. → Task 6.
4. **A bucket whose reset time passed with no request since**: the API marks it stale; the screen shows the limit
   and "no request since the reset", not the old used number. → Tasks 7 and 9.
5. **A redelivered message after a partly committed store**: the three writes of one message are one transaction,
   and a second delivery changes nothing. → Task 6.

---

# Part A — counting, message, store, read API (pull request 1)

### Task 1: Counting primitives in `spire-http`

**Files:**
- Create in `spire-http/src/main/java/dev/codespire/http/usage/`: `ForgeApiCall.java`, `LimitSnapshot.java`,
  `ForgeApiObserver.java`, `GitHubLimitHeaders.java`, `GitHubPathTemplate.java`, `ForgeApiSources.java`,
  `ForgeApiMeter.java`, `ForgeApiCounters.java`, `ForgeApiWindow.java`
- Test: `spire-http/src/test/java/dev/codespire/http/usage/` — one test class per class above that has logic

**Interfaces — Produces:**

```java
public record LimitSnapshot(String resource, long limit, long remaining, long used, Instant resetAt, Instant observedAt) {}
public record ForgeApiCall(String source, String method, String pathTemplate, int status, boolean limited,
                           LimitSnapshot snapshot /* nullable */, Integer retryAfterSeconds /* nullable */, Instant at) {}
public interface ForgeApiObserver { void observed(ForgeApiCall call); ForgeApiObserver NONE = call -> {}; }

public final class GitHubLimitHeaders {
    public static boolean limited(int status, HttpHeaders headers, String bodySnippet);   // the rule of GitHubClient.failure
    public static Integer retryAfterSeconds(HttpHeaders headers);                          // null when absent or not a number
    public static Optional<LimitSnapshot> snapshot(HttpHeaders headers, Instant observedAt);
}
public final class GitHubPathTemplate { public static String of(String path); }
public final class ForgeApiSources {
    public static final String UNIDENTIFIED_PREFIX = "unidentified|";
    public static String scm(String baseUrl, String botAccountId);     // blank id -> unidentified(baseUrl)
    public static String context(String baseUrl, String providerId);   // blank id -> unidentified(baseUrl)
    public static String unidentified(String baseUrl);
}
public final class ForgeApiMeter {
    public static final ForgeApiMeter NONE;
    public ForgeApiMeter(ForgeApiObserver observer, String source);
    public void record(String method, String path, int status, HttpHeaders headers, String bodySnippet); // never throws
    public void recordNoResponse(String method, String path);                                             // status 0
}
public final class ForgeApiCounters implements ForgeApiObserver {
    public static final int MAX_TYPES = 200;
    public ForgeApiWindow drain(Instant now);   // empty window when nothing was counted
    public void restore(ForgeApiWindow window); // adds a failed publish back
}
public record ForgeApiWindow(Instant start, Instant end, List<Count> counts, List<Limit> limits, List<Refusal> refusals) {
    public record Count(String source, String method, String pathTemplate, String statusClass, long calls, long limitedCalls) {}
    public record Limit(String source, LimitSnapshot snapshot) {}
    public record Refusal(String source, String resource, Instant refusedAt, Integer retryAfterSeconds, Instant resetAt) {}
    public boolean isEmpty();
}
```

Pinned behaviour:
- Source strings: `scm|<host>|<botAccountId>`, `context|<host>|<providerId>`, `unidentified|<host>`. `<host>` is the
  host of the base URL, lower case, with `:port` only when the URL names one.
- `GitHubPathTemplate.of` drops the query string, keeps a segment only when it is in the known-word list, and
  replaces every other segment with `{}`. Everything after `contents` is one `{}`. Build the word list from every
  path in `spire-scm-github`, `spire-context-github`, `spire-worksource-github`, `spire-context-code` and
  `ContextKeyValidator`.
- Status class: `2xx`, `3xx`, `4xx`, `5xx`, `none` (status 0).
- `ForgeApiCounters` keeps the newest snapshot per (source, resource) by `observedAt`, the newest refusal per
  (source, resource, `unknown` when the call has no snapshot), and **no snapshot for a source that starts with
  `unidentified|`**. Past `MAX_TYPES` distinct (source, method, template, status class) keys in one window, further
  new keys count under the template `other`.

- [ ] **Step 1: Write the failing tests**

```java
// GitHubPathTemplateTest
assertEquals("/repos/{}/{}/pulls/{}/files", GitHubPathTemplate.of("/repos/acme/web/pulls/17/files?per_page=100&page=2"));
assertEquals("/repos/{}/{}/contents/{}", GitHubPathTemplate.of("/repos/acme/web/contents/src/main/Secret.java?ref=feature/x"));
assertEquals("/repos/{}/{}/labels/{}", GitHubPathTemplate.of("/repos/acme/web/labels/review:%20approved"));
assertEquals("/repos/{}/{}/commits/{}/check-runs", GitHubPathTemplate.of("/repos/acme/web/commits/release/2.0/check-runs")); // a branch with a slash never leaks
assertEquals("/graphql", GitHubPathTemplate.of("/graphql"));
assertEquals("/{}/{}", GitHubPathTemplate.of("/totally/unknown"));

// GitHubLimitHeadersTest
snapshot(headers("x-ratelimit-resource","core","x-ratelimit-limit","5000","x-ratelimit-remaining","4990",
        "x-ratelimit-used","10","x-ratelimit-reset","1797000000"), T0)
        -> LimitSnapshot("core", 5000, 4990, 10, Instant.ofEpochSecond(1797000000L), T0)
snapshot(headers("x-ratelimit-reset","abc", ...), T0).isEmpty()          // Review Focus 1
snapshot(headers(/* no x-ratelimit-resource */), T0).isEmpty()
limited(429, none, "") == true; limited(403, headers("Retry-After","60"), "") == true;
limited(403, headers("x-ratelimit-remaining","0"), "") == true; limited(403, none, "API rate limit exceeded") == true;
limited(403, none, "Resource not accessible") == false; limited(404, headers("x-ratelimit-remaining","0"), "") == false;

// ForgeApiSourcesTest
assertEquals("scm|api.github.com|12345", ForgeApiSources.scm("https://api.github.com/", "12345"));
assertEquals("scm|ghe.example|7", ForgeApiSources.scm("https://ghe.example/api/v3", "7"));   // Review Focus 2
assertEquals("unidentified|api.github.com", ForgeApiSources.scm("https://api.github.com", ""));

// ForgeApiMeterTest
meter with an observer that throws -> record(...) returns normally            // counting never fails a request
meter.record("GET", "/repos/a/b/pulls/1?x=1", 200, headers, "") -> observer got source, "GET", "/repos/{}/{}/pulls/{}", 200, limited=false
ForgeApiMeter.NONE.record(...) does nothing

// ForgeApiCountersTest
two calls of one key -> one Count with calls == 2; a limited one -> limitedCalls == 1
drain() twice -> the second window isEmpty()
an older observedAt after a newer one -> the newer snapshot stays
a call from "unidentified|api.github.com" with a snapshot -> counts has it, limits is empty
201 distinct templates -> 200 keys plus one "other" with the rest
restore(window) then drain() -> the same counts
a limited call with no snapshot -> Refusal(resource "unknown")
```

- [ ] **Step 2: Implement the nine files** to the signatures and pinned behaviour above.
- [ ] **Step 3: Commit** — `git commit -m "Count forge API calls in memory"`

### Task 2: The two GitHub senders report each response

**Files:**
- Modify: `spire-scm-github/src/main/java/dev/codespire/scm/github/GitHubClient.java` (constructor, `execute`
  near line 406, `failure` near line 382)
- Modify: `spire-http/src/main/java/dev/codespire/http/PinnedJsonConfig.java`, `PinnedHttpTransport.java`
  (`execute` near line 246)
- Test: `spire-scm-github/src/test/java/dev/codespire/scm/github/GitHubClientUsageTest.java`,
  `spire-http/src/test/java/dev/codespire/http/PinnedTransportUsageTest.java`

**Interfaces:**
- Consumes: `ForgeApiMeter`, `GitHubLimitHeaders` (Task 1).
- Produces:
  - `public GitHubClient(GitHubConfig config, ObjectMapper mapper, ForgeApiMeter meter)`; the two-argument
    constructor stays and passes `ForgeApiMeter.NONE`.
  - `PinnedJsonConfig` gains a sixth component `ForgeApiMeter meter`, the existing five-argument constructor stays
    and passes `NONE`, and a wither `public PinnedJsonConfig withMeter(ForgeApiMeter meter)`.

Pinned behaviour: report only when the target is the API's own origin (`sameOrigin(target)`); report an
`IOException` with `recordNoResponse` and rethrow as today; `GitHubClient.failure` calls
`GitHubLimitHeaders.limited` and `retryAfterSeconds` in place of its own copy of the rule. The streamed
`getTail` reports with an empty body snippet.

- [ ] **Step 1: Write the failing tests** (WireMock, as the existing tests of both modules do)

```java
// GitHubClientUsageTest
GET /repos/acme/web/pulls/5 -> 200 with limit headers: one call, template "/repos/{}/{}/pulls/{}", snapshot.remaining == 4990
POST -> 403 with Retry-After: 60 : one call, limited == true, retryAfterSeconds == 60, and GitHubApiException.rateLimited() still true
GET that answers 302 to another host, which answers 200: exactly ONE call observed (the 302)       // foreign hop not counted
base URL "http://localhost:<port>/api/v3", GET /user: template "/user"                              // Review Focus 2
an observer that throws: getJson still returns the body
connection refused: one call with status 0, and the UncheckedIOException is still thrown

// PinnedTransportUsageTest
a PinnedJsonClient built from config.withMeter(meter): GET -> one call with the template
a config built with the five-argument constructor: no call observed, no NullPointerException
```

- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** — `git commit -m "Report every GitHub API response to the meter"`

### Task 3: Wire record and the context credential's provider id

**Files:**
- Create: `spire-contract/src/main/java/dev/codespire/contract/usage/ForgeApiUsageReported.java`
- Modify: `spire-contract/src/main/java/dev/codespire/contract/context/ContextCredential.java`
- Modify: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/context/WorkerContextCredentials.java`
  (near line 36)
- Modify: the contract schema snapshot file that `ContractSchemaSnapshotTest` compares (regenerate as that test's
  failure message says)
- Test: `spire-contract/src/test/java/dev/codespire/contract/usage/ForgeApiUsageReportedTest.java`, the existing
  `ContextCredential` and `WorkerContextCredentials` tests

**Interfaces — Produces:**

```java
public record ForgeApiUsageReported(String instanceId, Instant windowStart, Instant windowEnd,
                                    List<Count> counts, List<Limit> limits, List<Refusal> refusals) {
    public record Count(String source, String method, String pathTemplate, String statusClass, long calls, long limitedCalls) {}
    public record Limit(String source, String resource, long limit, long remaining, long used, Instant resetAt, Instant observedAt) {}
    public record Refusal(String source, String resource, Instant refusedAt, Integer retryAfterSeconds, Instant resetAt) {}
}
```

`ContextCredential` gains a last component `String providerId` (nullable), a compatibility constructor with the
seven old components that passes `null`, and `public ContextCredential withProviderId(String providerId)`. Every
existing wither of the record must carry `providerId` through. `WorkerContextCredentials` sets it from the context
provider's UUID.

- [ ] **Step 1: Write the failing tests**

```java
// ForgeApiUsageReportedTest: a JSON round trip with one of each nested record is equal to the original;
//   JSON without "refusals" reads as an empty list, not null
// ContextCredential: JSON written without providerId reads with providerId == null (an older orchestrator);
//   each existing wither keeps a set providerId
// WorkerContextCredentials: the packed credential's providerId equals the provider's id
```

- [ ] **Step 2: Implement**, then update the schema snapshot.
- [ ] **Step 3: Commit** — `git commit -m "Add the forge API usage message and the context provider id"`

### Task 4: Every GitHub client gets its source

**Files:**
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/usage/ForgeApiCountersProducer.java`,
  `spire-review-worker/src/main/java/dev/codespire/worker/adapters/ForgeApiCountersProducer.java` (each an
  `@ApplicationScoped` producer of one `ForgeApiCounters`)
- Modify: `spire-orchestrator/.../provider/ProviderClients.java` (the nine `new GitHubClient(` sites near lines
  288–424, `workSource` near line 75, `accountHttp` send near line 258),
  `spire-orchestrator/.../context/ContextKeyValidator.java` (the GitHub sends near lines 145 and 199),
  `spire-review-worker/.../adapters/WorkerScmClients.java` (line 118),
  `spire-review-worker/.../adapters/WorkerContextClients.java` (the `github` cases, line 156 among them),
  `spire-context-github/.../GitHubApiConnection.java` and `GitHubIssueConfig.java`,
  `spire-context-code/.../CodeContextConfig.java` and `GitHubSourceFileReader.java`,
  `spire-worksource-github` where it builds its transport
- Test: `ProviderClientsUsageTest`, `WorkerScmClientsUsageTest`, `WorkerContextClientsUsageTest` beside the classes

**Interfaces:**
- Consumes: `ForgeApiCounters`, `ForgeApiMeter`, `ForgeApiSources`, `GitHubClient(config, mapper, meter)`,
  `PinnedJsonConfig.withMeter`.
- Produces: `GitHubIssueConfig` and `CodeContextConfig` each gain a `ForgeApiMeter meter` they pass to their
  transport (compatibility constructors pass `NONE`).

Which source each site uses:

| Site | Source |
|---|---|
| `ProviderClients` clients built from a `ScmProvider`, and `workSource` | `scm(provider.baseUrl(), provider.botAccountId())` |
| `ProviderClients` line 424 (bare base URL and secret), `accountHttp` GitHub calls, `ContextKeyValidator` GitHub calls | `unidentified(baseUrl)` |
| `WorkerScmClients` | `scm(cred.baseUrl(), cred.botAccountId())` |
| Worker GitHub Issues context client | `context(cred.baseUrl(), cred.providerId())` |
| Worker `GitHubSourceFileReader` | `scm(...)` when its token is the SCM account's, else `context(...)`; read `WorkerContextClients` to see which credential fills `CodeContextConfig` |

`accountHttp` and `ContextKeyValidator` use their own `HttpClient`: after each GitHub response call
`meter.record(method, path, status, response.headers(), "")`. Only for the `github` and `github-issues` types.

Before this task, grep `spire-gateway/src/main` for a GitHub API call (`GitHubClient(`). The spec found none. If
one exists, give the gateway a producer and a flush (Task 5) too and say so in the pull request.

- [ ] **Step 1: Write the failing tests** — each test builds the client through the real factory against WireMock,
  makes one call, and asserts the one `Count` in `counters.drain(now)` has the source of the table above. One case
  each for: an SCM account with a bot id, one with a blank bot id (`unidentified|…`), a work source, the manual
  register read, the connection check, the context key check, the worker's SCM client, the worker's issue client,
  the worker's file reader. A Bitbucket or GitLab client makes no count.
- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** — `git commit -m "Give every GitHub client its usage source"`

### Task 5: Publish one summary a minute

**Files:**
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/usage/ForgeApiUsageFlush.java`,
  `spire-review-worker/src/main/java/dev/codespire/worker/adapters/ForgeApiUsageFlush.java`
- Modify: both services' `src/main/resources/application.yml` (an outgoing channel `forge-api-usage-out` on topic
  `cs.forge-api-usage`, String key serializer, a JSON value serializer in the style of the neighbouring channels;
  `spire.forge-api-usage.flush-interval: 60s`)
- Modify: `spire-orchestrator/.../dlq/DlqTopics.java` (add `FORGE_API_USAGE = "cs.forge-api-usage"` and whatever
  `DlqTopics`' own tests require of a new topic)
- Modify: the compose files and the Helm chart only if they list topics by name (grep `cs.agent-reviews` in
  `deploy/`; today it is created by the broker's auto-create, and this topic follows it)
- Test: `ForgeApiUsageFlushTest` in each service (plain unit test with a fake emitter)

**Interfaces:**
- Consumes: `ForgeApiCounters.drain/restore`, `ForgeApiUsageReported`.
- Produces: in each service

```java
@ApplicationScoped
public class ForgeApiUsageFlush {
    static final String INSTANCE_ID;   // "<service name>-" + UUID.randomUUID(), fixed for the process
    @Scheduled(every = "${spire.forge-api-usage.flush-interval:60s}", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void flush();
    void onStop(@Observes ShutdownEvent event);   // one last flush
    static ForgeApiUsageReported toMessage(String instanceId, ForgeApiWindow window);
}
```

Pinned behaviour: an empty window publishes nothing; the message key is the instance id; a failed publish calls
`counters.restore(window)` and logs one WARN with no payload; `flush` never throws out of the scheduler.

- [ ] **Step 1: Write the failing tests**

```java
nothing counted -> the emitter got no message
two calls counted -> one message, key == INSTANCE_ID, counts.size() == 1, calls == 2
the emitter fails -> the next flush's message holds the same two calls
shutdown with counted calls -> one message
toMessage copies every Count, Limit and Refusal field
```

- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** — `git commit -m "Publish forge API usage once a minute"`

### Task 6: Store the messages

**Files:**
- Create: `spire-orchestrator/src/main/resources/db/migration/V148__forge_api_usage.sql` (use the next free number
  if master moved)
- Create in `spire-orchestrator/src/main/java/dev/codespire/orchestrator/usage/`: `ForgeApiUsageStore.java`,
  `ForgeApiUsageConsumer.java`, `ForgeApiUsageDeserializer.java` (never throws, as
  `factory/HarnessImageResultDeserializer.java`), `ForgeApiUsageSweep.java`
- Modify: `spire-orchestrator/src/main/resources/application.yml` (incoming channel `forge-api-usage-in`, group
  `spire-orchestrator-forge-api-usage`, offset reset `earliest`, dead-letter queue `cs.dlq`)
- Test: `ForgeApiUsageStoreTest` (a database test in the style of the module's other store tests),
  `ForgeApiUsageDeserializerTest`

**Interfaces — Produces:**

```sql
CREATE TABLE forge_api_usage (
    instance_id TEXT NOT NULL, window_start TIMESTAMPTZ NOT NULL, source TEXT NOT NULL, method TEXT NOT NULL,
    path_template TEXT NOT NULL, status_class TEXT NOT NULL, calls BIGINT NOT NULL, limited_calls BIGINT NOT NULL,
    PRIMARY KEY (instance_id, window_start, source, method, path_template, status_class));
CREATE INDEX forge_api_usage_window ON forge_api_usage (window_start);
CREATE TABLE forge_api_limit (
    source TEXT NOT NULL, resource TEXT NOT NULL, limit_value BIGINT NOT NULL, remaining BIGINT NOT NULL,
    used BIGINT NOT NULL, reset_at TIMESTAMPTZ NOT NULL, observed_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (source, resource));
CREATE TABLE forge_api_refusal (
    source TEXT NOT NULL, resource TEXT NOT NULL, refused_at TIMESTAMPTZ NOT NULL,
    retry_after_seconds INTEGER, reset_at TIMESTAMPTZ,
    PRIMARY KEY (source, resource));
```

```java
public class ForgeApiUsageStore {
    public void store(ForgeApiUsageReported message);                 // one transaction
    public int deleteUsageBefore(Instant cutoff);
    public List<UsageRow> usageSince(Instant from);                   // summed over instances and windows
    public List<LimitRow> limits();
    public List<RefusalRow> refusals();
    public record UsageRow(String source, String method, String pathTemplate, long calls, long limitedCalls) {}
    public record LimitRow(String source, String resource, long limit, long remaining, long used, Instant resetAt, Instant observedAt) {}
    public record RefusalRow(String source, String resource, Instant refusedAt, Integer retryAfterSeconds, Instant resetAt) {}
}
```

Pinned behaviour: a usage write replaces the row (`ON CONFLICT … DO UPDATE SET calls = EXCLUDED.calls, …`); a limit
write applies only `WHERE forge_api_limit.observed_at < EXCLUDED.observed_at`; a refusal write only when
`refused_at` is newer; a limit whose source starts with `unidentified|` is not stored even if a message carries one.
`ForgeApiUsageSweep` runs every 24 h and deletes usage older than 90 days. The consumer is `@Blocking`, ignores a
null payload and lets a store failure reach the dead-letter queue.

- [ ] **Step 1: Write the failing tests**

```java
store(m) twice -> usageSince sums calls once                                          // Review Focus 5
two messages, different instanceId, same window and key, calls 3 and 4 -> usageSince gives 7
a limit observed at T2, then one observed at T1 < T2 -> limits() still has T2's remaining   // Review Focus 3
a message whose third count violates a constraint -> none of its rows is stored (one transaction)  // Review Focus 5
a limit for "unidentified|api.github.com" -> limits() is empty
deleteUsageBefore(now - 90 days) removes the old row and keeps a row of yesterday
the deserializer returns null for the bytes "not json"
```

- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** — `git commit -m "Store forge API usage in the orchestrator"`

### Task 7: Read API

**Files:**
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/usage/ForgeApiUsageResource.java`,
  `ForgeApiSourceLabels.java`
- Test: `ForgeApiUsageResourceTest`, `ForgeApiSourceLabelsTest`

**Interfaces — Produces:** `GET /api/usage/forge-api?period=24h|7d|30d|90d` (default `24h`; anything else is 400),
`@RolesAllowed({"spire-viewer", "spire-admin"})`, answering:

```java
public record ForgeApiUsage(Instant asOf, String period, List<Account> accounts, List<RequestType> requestTypes) {}
public record Account(String source, String label, String kind /* scm | context | unidentified */,
                      List<UUID> accountIds /* the ScmProvider ids this source maps to */,
                      List<Bucket> buckets, long calls, long limitedCalls) {}
public record Bucket(String resource, long limit, Long used, Long remaining, Instant resetAt, Instant observedAt, boolean stale) {}
public record RequestType(String method, String pathTemplate, Map<String, Long> callsBySource, long limitedCalls) {}
```

Pinned behaviour:
- `ForgeApiSourceLabels.label(source)`: the names of every enabled-or-not `ScmProvider` with that host and bot
  account id, sorted and joined with ", "; a context provider's name; `"Unidentified"`; and
  `"Removed account (<id>)"` when nothing maps.
- A bucket with `resetAt` before now is `stale = true` with `used` and `remaining` null.
- An account appears when it has usage in the period **or** a stored limit. `requestTypes` is sorted by total calls,
  highest first.
- The answer holds no key and no token.

- [ ] **Step 1: Write the failing tests**

```java
period=1y -> 400
two ScmProviders named "mole" and "mole-eu" with one bot id -> label "mole, mole-eu", accountIds has both
a source with no provider -> label "Removed account (12345)"
a limit whose resetAt is one minute ago -> stale, used == null, remaining == null, limit kept     // Review Focus 4
usage of yesterday is in 24h? no (25 h old) ; in 7d? yes
an unidentified source -> buckets empty, calls counted
nothing stored -> accounts and requestTypes are empty lists
```

- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit** — `git commit -m "Serve forge API usage to the dashboard"`

### Task 8: Documents, changelog, pull request 1

**Files:**
- Create: `changelog.d/added-github-request-monitoring.md` (front matter as `changelog.d/README.md`; headline
  "Spire counts its GitHub API requests and reads each account's rate limit"; `refs` the pull request once it has a
  number)
- Modify: `docs/CONTRACT.md` (the message and the topic `cs.forge-api-usage`, with the line that it is keyed by
  instance id and why), `docs/DATA-MODEL.md` (the three tables), `docs/UNVERIFIED.md` (the spec's "Not proven until
  live" entry, plus: no live deployment has published or stored a usage message), `docs/HISTORY.md` (Upgrading:
  roll the orchestrator before the review worker), `CLAUDE.md` Status (one bullet, "built, not live-proven")

- [ ] **Step 1: Write the documents and the fragment.**
- [ ] **Step 2: Commit, push, open the pull request, set the review label.**

```bash
git push -u origin feat/github-ratelimits
gh pr create --base master --title "Count GitHub API requests and read each account's rate limit" --body-file <file>
node "$HOME/.claude/skills/pr-review/scripts/pr-review.mjs" request-review --pr <n>
gh pr checks <n> --watch
```

Expected: `testFast`, `testServicesRest`, `testServicesDocker`, `changelog` and the UI job green.

- [ ] **Step 3: Mutation-check** the guards of Tasks 1, 2, 6 and 7 (the redirect hop, the swallowed observer fault,
  the unidentified snapshot, the newer-wins limit, the replace write, the stale bucket). Push only test changes it
  forces, before the last review round.
- [ ] **Step 4: Live check on the local dev stack** (never on `spired.dev`): start the stack from this branch with
  `--build`, re-run one review on `artyomsv/spire-test`, wait two minutes, then read
  `http://localhost:34080/api/usage/forge-api?period=24h` in the signed-in browser. Expected: one account with a
  `core` bucket whose limit and remaining are numbers, and request types that include a pull request read. Record
  the result in `docs/UNVERIFIED.md`.

---

# Part B — the dashboard block (pull request 2)

### Task 9: "GitHub requests" on the dashboard

**Files:**
- Create: `spire-ui/src/forgeApiUsageApi.ts`,
  `spire-ui/src/components/dashboard/DashboardForgeRequests.tsx`, `DashboardForgeRequests.test.tsx`
- Modify: `spire-ui/src/components/dashboard/useDashboardData.ts`, `Dashboard.tsx` (below `DashboardLimits`, line
  77), `dashboardTestData.tsx`, `spire-ui/src/useReviewChanges.ts` (beside line 30), `spire-ui/docs/WIDGETS.md`
- Create: `changelog.d/added-github-requests-dashboard.md`

**Interfaces:**
- Consumes: `GET /api/usage/forge-api` (Task 7).
- Produces:

```ts
export interface ForgeApiBucket { resource: string; limit: number; used: number | null; remaining: number | null; resetAt: string; observedAt: string; stale: boolean }
export interface ForgeApiAccount { source: string; label: string; kind: 'scm' | 'context' | 'unidentified'; accountIds: string[]; buckets: ForgeApiBucket[]; calls: number; limitedCalls: number }
export interface ForgeApiRequestType { method: string; pathTemplate: string; callsBySource: Record<string, number>; limitedCalls: number }
export interface ForgeApiUsage { asOf: string; period: string; accounts: ForgeApiAccount[]; requestTypes: ForgeApiRequestType[] }
export const forgeApiUsageKeys = { all: ['forge-api-usage'] as const, read: (period: DashboardPeriod) => ['forge-api-usage', period] as const };
export function fetchForgeApiUsage(period: DashboardPeriod): Promise<ForgeApiUsage>;
```

`useDashboardData` adds a third `useQuery` (`forgeApiUsageKeys.read(period)`, `placeholderData: keepPreviousData`),
returns it as `forgeRequests`, and `refresh` invalidates `forgeApiUsageKeys.all`. `useReviewChanges` adds
`noticeLive(client, { queryKey: forgeApiUsageKeys.all })`. No timer anywhere.

The block, with exact copy:
- Heading "GitHub requests"; under it "Updated <time of asOf>".
- Per account: its label; per bucket a `SegmentBar` (or `Gauge`, whichever WIDGETS.md gives for a used-of-cap bar),
  the text `<used> / <limit>` with thousands separators, and "resets <local time>". The bucket name is shown as
  "REST" for `core`, "GraphQL" for `graphql`, else the resource name as sent.
- A stale bucket: `— / <limit>` and "no request since the reset".
- An unidentified account: its count and "Limits unknown: save the account again to identify it".
- Bar colour by share left: reuse the step colours of `costDisplay.ts` (above 50% left plain, 50% to 25% yellow,
  25% to 10% orange, below 10% red).
- A table: "Request type", one column per account label, "Limited". Rows from `requestTypes`, the first 15, then
  "Show all <n>".
- No accounts: "No requests yet". A failed read: the same error presentation as `DashboardLimits`.

- [ ] **Step 1: Write the failing tests** (through `renderWithQuery`)

```ts
two accounts, one with core 3100/5000 and graphql 210/5000 -> both labels, "3,100 / 5,000", "REST", "GraphQL"
a stale bucket -> "— / 5,000" and "no request since the reset", and no used number        // Review Focus 4
an unidentified account -> "Limits unknown: save the account again to identify it", no bar
remaining 400 of 5000 -> the bar has the red class
accounts: [] -> "No requests yet"
20 request types -> 15 rows and "Show all 20"; after a click, 20 rows
a failed read -> the error text, and no "No requests yet"
useReviewChanges: a {"changed":["x"]} frame re-reads forgeApiUsageKeys.all
```

- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit, push, open pull request 2, set the review label, read CI.** Expected: the UI job and
  `changelog` green.
- [ ] **Step 4: Live check** on the local dev stack (rebuild the UI image; a hash-route navigation does not reload
  the bundle, so reload the page): the block shows the account and its bars after one review.

---

# Part C — the Accounts row and the bell (pull request 3)

### Task 10: "Left" on each row of Settings → Accounts

**Files:**
- Modify: `spire-ui/src/components/SettingsProviders.tsx`, `SettingsProviders.accounts.test.tsx`
- Create: `changelog.d/added-github-limit-on-accounts-and-bell.md` (covers Task 11 too)

**Interfaces:** Consumes `forgeApiUsageKeys.read('24h')`, `fetchForgeApiUsage`, `ForgeApiAccount.accountIds`.

Each row of type `github` finds the account whose `accountIds` includes its id and shows its `core` bucket:
`<remaining> of <limit> left, resets <local time>`; a stale bucket `<limit> of <limit> left`; no account or no
`core` bucket `—`. Other forge types show nothing. A failed usage read shows `—` and does not disturb the list.

- [ ] **Step 1: Write the failing tests**

```ts
a github row whose id is in accountIds, core 1900 left of 5000 -> "1,900 of 5,000 left"
a github row with no matching account -> "—"
a gitlab row -> no limit text at all
the usage read fails -> the accounts list still renders, the row shows "—"
```

- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit.**

### Task 11: Two attention rows

**Files:**
- Create: `spire-orchestrator/src/main/java/dev/codespire/orchestrator/attention/ForgeApiLimitAttentionRows.java`
- Modify: `spire-orchestrator/.../attention/AttentionQueries.java` (beside line 94),
  `spire-orchestrator/src/main/resources/application.yml` (`spire.forge-api-usage.low-percent: 10`)
- Modify: the UI's attention code list if it maps codes to icons or links (grep `REVIEW_CHECKS_UNREADABLE` in
  `spire-ui/src`)
- Modify: `docs/UNVERIFIED.md`, `CLAUDE.md` Status
- Test: `ForgeApiLimitAttentionRowsTest` (database test, as the other attention row tests)

**Interfaces:**
- Consumes: the tables of Task 6, `ForgeApiSourceLabels.label` (Task 7), `AttentionView`.
- Produces: `static void collect(Connection connection, Instant now, int lowPercent, ForgeApiSourceLabels labels, List<AttentionView> rows)`
  with the codes `FORGE_API_LIMIT_LOW` and `FORGE_API_LIMITED`, both `Severity.WARNING`, not dismissable, action
  `/` (the dashboard).

Pinned behaviour and copy:
- `FORGE_API_LIMIT_LOW`: one row per (source, resource) with `reset_at > now` and
  `remaining * 100 < limit_value * lowPercent`. Message: "<label> has <remaining> of <limit> GitHub <bucket>
  requests left until <reset time UTC>. Reviews on this account may be refused until then."
- `FORGE_API_LIMITED`: one row per (source, resource) in `forge_api_refusal` that is still open. Open until
  `reset_at`, else `refused_at + retry_after_seconds`, else `refused_at + 1 hour`. Message: "GitHub refused a
  request of <label> for <bucket; "a secondary limit" for unknown>. It accepts requests again at <time UTC>."
- The subject of both rows is the label. `<bucket>` is "REST" for `core`, "GraphQL" for `graphql`.

- [ ] **Step 1: Write the failing tests**

```java
remaining 499 of 5000, reset in 10 min -> one FORGE_API_LIMIT_LOW; remaining 500 -> none       // the boundary
remaining 10 of 5000, reset one minute ago -> none
a refusal with reset_at in 5 min -> one FORGE_API_LIMITED; with reset_at one minute ago -> none
a refusal with no reset_at, retry_after 60, refused 30 s ago -> one row; refused 61 s ago -> none
a refusal with neither, refused 59 min ago -> one row; 61 min ago -> none
resource "unknown" -> the message says "a secondary limit"
two low buckets of one source -> two rows, never one per request
```

- [ ] **Step 2: Implement.**
- [ ] **Step 3: Commit, push, open pull request 3, set the review label, read CI.**
- [ ] **Step 4: Mutation-check** the low boundary and the three clearing rules.
- [ ] **Step 5: Live check** on the local dev stack: the Accounts row shows the number left. The two attention rows
  cannot be forced without spending a real limit; say so in `docs/UNVERIFIED.md` ("proven against a test database
  only").
