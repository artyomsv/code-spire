# GitHub request monitoring

Status: design, 2026-12-19. Not built.

## Intent

The operator sees, in the dashboard, how many requests each GitHub account of the deployment makes, of which type,
and how much of GitHub's rate limit each account has left.

## Why (evidence)

- The operator's personal GitHub account started to hit API rate limits. The deployment may do the same under load,
  and nothing shows how close it is.
- Production logs (`spired.dev`, four services, 7 hours since the last deploy, read 2026-12-19) hold **no line per
  GitHub request**. They show 0 rate-limit errors and 5 "Code scanning alerts not read … GitHubApiException" lines with
  no status. Request counts cannot be read from logs.
- The code reads GitHub's limit headers only after a failure (`GitHubClient.failure`). The build has no metrics
  library.
- The deployment uses two GitHub accounts today (mole, beaver). A third is planned.

## Operator's decisions (2026-12-19)

1. The numbers are shown **in the app**, not in an external tool.
2. Each service counts in memory and sends **one summary message a minute**; the orchestrator stores it.
3. Counts and limits are **per GitHub account**.
4. Shown in three places: a block on the dashboard, a warning in the attention bell, and a "left" number on each row
   of Settings → Accounts.

## Goals

- Count every request the deployment sends to a GitHub API host, by account, request type and outcome.
- Show GitHub's own limit numbers (limit, used, remaining, reset time) per account and per limit bucket.
- Count the requests GitHub refused because of a limit.
- Work unchanged with several copies of a service and with any number of accounts.

## Non-goals

- Making fewer requests (caching `/user`, conditional requests). The numbers will show where that pays.
- Slowing down or queueing requests before a limit is reached.
- Plain git traffic (clone, fetch). It does not use the API limit.
- GitLab and Bitbucket. Names stay neutral ("forge API") so they can follow; nothing is built for them.
- A Prometheus or Grafana feed. The in-memory counters make it a small later step.
- One row or one log line per request.

## Anti-goals

- A request must never fail, wait or change because of the counting. A fault in the counting is swallowed with one
  WARN and the request goes on.
- No token, no full path, no repository name, no branch name and no query string is stored or sent in a message.
- No hard-coded limit value (5,000 or any other). Every limit shown comes from a header GitHub sent.
- No fallback number shown as live. With no observation yet, the screen shows "No requests yet".

## Constraints

- Everything between services is an async message (ARCHITECTURE). The review worker does not write to the
  orchestrator's schema.
- The dashboard does not poll (live-data design). Server data is read through React Query and re-read on a notice.
- Wire records live in `spire-contract`, which allows only the JDK and `jackson-annotations`.
- Every pull request that changes shipped code adds a changelog fragment.

## How it works today

- `spire-scm-github`'s `GitHubClient.execute` sends almost every GitHub request (about 60 call sites in 15 classes).
  A new `GitHubClient` is built per use in the orchestrator (`ProviderClients`) and the review worker
  (`WorkerScmClients`).
- `spire-context-github` and `spire-worksource-github` send through `spire-http`'s `PinnedHttpTransport`
  (`GitHubApiConnection`).
- `spire-context-code`'s `GitHubSourceFileReader` (review worker, `WorkerContextClients`) reads file contents
  through `PinnedJsonClient`.
- `ProviderClients.accountHttp` (the connection check of Settings → Accounts, `probeScopes`) and
  `ContextKeyValidator` (the context key check: `/user` and a contents read) each send with their own
  `HttpClient`, before an account or a context provider is saved.
- A work source (`ProviderClients.workSource`) is built from an SCM account's secret, not from a context provider.
- The orchestrator knows an account as `ScmProvider` (UUID, name, base URL, bot account id). The worker gets
  `ScmCredential`, which has the base URL, `botAccountId` and `botUsername`, and **no provider UUID**.
  `bot_account_id` may be blank (`NOT NULL DEFAULT ''`, V3) until the account is saved again.
- The worker gets a context key as `ContextCredential`, which has **no provider id** either.

## Approaches

1. **A summary message once a minute (chosen).** Each service instance counts in memory and publishes one message a
   minute. The orchestrator stores it. Follows the message rule; costs nothing per request. A crashed instance loses
   at most one minute of counts; the limit numbers stay right because the next response carries them again.
2. **A shared table.** Each service writes its summary to one table. Less code, but the worker would write into the
   orchestrator's schema, which no service does.
3. **One row per request.** Exact, but adds a database write to every GitHub call. Dropped.

The operator chose 1.

## Design

### 1. Capture

- A small observer interface in `spire-http` (my call: it is the one module both clients already depend on):
  one method that takes one observed call. The default is a no-op, so tests and other forges need no change.
- **Observed call**: source, HTTP method, path template, status code, limited (yes/no), and the limit snapshot if the
  response carried one.
- `GitHubClient.execute` and `PinnedHttpTransport`'s send report after each response. Only requests to the API's own
  origin are reported: a redirect hop to a storage host carries no token and is not an API request. An I/O failure
  with no response is reported with status 0.
- `ProviderClients.accountHttp`, `ContextKeyValidator` and `GitHubSourceFileReader` report their GitHub calls
  too.
- **Limited** uses the rule `GitHubClient.failure` already has (429, or 403 with `Retry-After`, a zero
  `x-ratelimit-remaining`, or "rate limit" in the body). Move it to one place and use it for both.
- **Limit snapshot** from the headers `x-ratelimit-resource`, `-limit`, `-remaining`, `-used`, `-reset` (epoch
  seconds). A response with no such headers has no snapshot.

### 2. Source: which account

The source is the thing GitHub counts against: **API host + GitHub user id**.

- **A call made with an SCM account's token**: `scm|<api host>|<botAccountId>`. This covers the SCM clients, a work
  source and any code-context read that uses the account's token. Both services can build it; the orchestrator maps
  it back to its accounts by host and bot account id. Two spire accounts on one GitHub user share one source, which
  is true to GitHub.
- **A call made with a context provider's key**: `context|<api host>|<context provider id>`, shown under that
  provider's name. `ContextCredential` gains a nullable `providerId` so the worker can build it (my call: one
  additive field, set through a wither so no rebuild site drops it). When the key belongs to the same GitHub user
  as a bot account, that user shows as two rows with the same bars. That is accepted: it is true, and resolving
  the user would cost a request.
- **A call with no known identity**: `unidentified|<api host>`. This is an account whose bot id is still blank, the
  manual-register read, and the two pre-save checks. Its requests are counted, so "every request" holds. Its limit
  snapshots are **not** kept, because they would mix different accounts into one bar. The screen shows the counts
  with "Limits unknown: save the account again to identify it".

The source is a string in the message and the tables. The token is never part of it, hashed or not.

### 3. Request type

`<METHOD> <path template>`, for example `GET /repos/{}/{}/pulls/{}/files`.

- The template keeps a path segment only when it is in a fixed list of known GitHub words (`repos`, `pulls`,
  `issues`, `comments`, `reviews`, `files`, `commits`, `check-runs`, `status`, `labels`, `contents`, `actions`,
  `jobs`, `logs`, `user`, `users`, `graphql`, `code-scanning`, `alerts`, `compare`, `git`, `refs`, `merge`,
  `requested_reviewers`, `collaborators`, `permission`, … the builder completes it from the call sites). Every other
  segment becomes `{}`. Everything after `contents/` is one `{}`. The query string is dropped.
- This is an allowlist on purpose: an unknown path can never create unbounded types or leak a name.
- A guard caps distinct types per instance window at 200; the rest are counted as `other`.
- GraphQL is one type, `POST /graphql`. Its cost in points is visible in the `graphql` limit bucket.

### 4. Counters and the message

- One thread-safe counter set per service instance: calls and limited calls per (source, method, template, status
  class `2xx`/`3xx`/`4xx`/`5xx`/`none`), and the newest snapshot per (source, resource).
- Every 60 s (config `spire.forge-api-usage.flush-interval`, default `60s`) and on shutdown, the instance drains the
  counters into one message and publishes it. Nothing counted means no message. If the publish fails, the drained
  counts are added back for the next window.
- New wire record `ForgeApiUsageReported` in `spire-contract`: `instanceId` (service name + a UUID made at startup),
  `windowStart`, `windowEnd`, the list of counts, the list of snapshots (each with `observedAt`), and the list of
  refusals (source, resource or `unknown`, `refusedAt`, `retryAfterSeconds` and `resetAt` when GitHub sent them;
  the newest per source and resource in the window).
- New topic `cs.forge-api-usage`, keyed by `instanceId`. It is not keyed by `reviewId` because it belongs to no
  review; this is the one deliberate exception and the CONTRACT topic table says so.
- The orchestrator publishes its own counts the same way and consumes them like any other instance's (my call: one
  path, no special case).

### 5. Store (orchestrator, next free migration, V148 today)

- `forge_api_usage` — key (`instance_id`, `window_start`, `source`, `method`, `path_template`, `status_class`);
  values `calls`, `limited_calls`. A write **replaces** the row, so a redelivered message changes nothing.
- `forge_api_limit` — key (`source`, `resource`); values `limit_value`, `remaining`, `used`, `reset_at`,
  `observed_at`. A write applies only when its `observed_at` is newer.
- `forge_api_refusal` — key (`source`, `resource`); values `refused_at`, `retry_after_seconds`, `reset_at`
  (both nullable). The newest `refused_at` wins. A refusal with no `x-ratelimit-resource` (a secondary limit) is
  stored under the resource `unknown`. It is in the first migration although its attention row ships in slice 3.
- A daily sweep deletes `forge_api_usage` rows older than 90 days (the dashboard's longest period).
- Nothing here is sensitive: no encryption.

### 6. Read API

`GET /api/usage/forge-api?period=24h|7d|30d|90d`, same roles as `/api/usage`.

- `accounts`: per source, its label and its limit buckets (resource, limit, used, remaining, reset time, observed
  time). The label is the names of every account or context provider the source maps to today, joined
  ("mole, mole-eu"); "Unidentified" for an unidentified source; "Removed account (<GitHub user id>)" for a source
  that maps to nothing any more.
- `requestTypes`: per method and template, calls per source in the period, and limited calls.
- A bucket whose reset time has passed is returned as stale: the screen shows the limit and "no request since the
  reset", never the old used number.

### 7. Screens

**Dashboard block** (`components/dashboard/`, plain SVG like the others; add it to WIDGETS.md), below seat usage:

```
GitHub requests                              [24h] 7d 30d 90d

mole     REST     ████████░░░░  3,100 / 5,000   resets 14:00
         GraphQL  █░░░░░░░░░░░    210 / 5,000   resets 14:00
beaver   REST     █░░░░░░░░░░░    240 / 5,000   resets 14:20

Request type                           mole   beaver   limited
GET  /repos/{}/{}/pulls/{}/files        820      12        0
POST /repos/{}/{}/pulls/{}/reviews       95       0        2
```

(Numbers in the sketch are an example.) There is one row group and one table column per **source**, under its
label. The bars are GitHub's own numbers. The table follows the dashboard's period.
The bar colour follows the share left (the builder picks the steps from the existing cost colours).

**Settings → Accounts**: each GitHub row shows the REST bucket, "1,900 of 5,000 left, resets 14:00", or "—" with
no observation.

**Fresh data without polling**: both screens read one React Query key declared in `api.ts`. The reviews change feed
that already re-reads the dashboard re-reads this key too, and so does every open. The block says "Updated <time>".
On a deployment where no review changes (work-source scans, check sweeps), the open screen can be older than one
flush interval until the next notice or open. That is accepted (my call): the two attention rows are raised on the
server when a message is stored and reach the bell over its own socket, so a low limit is never missed. A feed of
its own for this block is a later step if the operator wants it.

### 8. Attention

Two rows, in the pattern of `ChecksUnreadableAttentionRows`:

- `FORGE_API_LIMIT_LOW`: a bucket has less than 10% left (config, default 10). It clears when the bucket resets or
  rises above the mark.
- `FORGE_API_LIMITED`: GitHub refused a request for a limit, read from `forge_api_refusal`. It names the source's
  label and the bucket ("a secondary limit" for `unknown`). It clears at `reset_at`, else at `refused_at` plus
  `retry_after_seconds`, else one hour after `refused_at`.

One row per source and bucket, never one per request.

## Scaling

- **Several copies of a service**: each sends its own message under its own `instanceId`; counts are summed at read
  time. Limit snapshots are not summed: GitHub's counter is per account, so the newest wins.
- **Several orchestrators**: one consumer group, so each message is stored once; the replace-write makes a
  redelivery harmless.
- **More accounts**: a new source appears with its first request. No code or configuration.

## Rollout

Roll the orchestrator first (table, topic consumer), then the review worker. A worker that publishes before the
orchestrator consumes loses nothing: the messages wait on the topic.

## Build order

1. Capture, counters, message, store and the read API. Checked by tests and one `curl` of the API.
2. The dashboard block.
3. The Accounts row and the two attention rows.

Each slice is one pull request with a changelog fragment.

## Left to the builder

- The full list of known path words, from the call sites.
- Class and package names, the observer's exact shape, how a client receives its source.
- How the topic is created in each deployment form (compose, chart), following the existing topics.
- Colour steps of the bars; the block's place in the dashboard grid.
- Whether the gateway sends any GitHub API request (it depends on `spire-scm-github`; none was found). If it does,
  it reports like the others.

## Tests that must exist

- Path template: a branch name, a file path and a label name never reach a type (the discriminating cases).
- A counting fault does not fail the request.
- A redelivered message does not double a count; an older snapshot does not replace a newer one.
- Two instances' counts add up; their snapshots do not.
- A foreign-origin redirect hop is not counted.
- An unidentified source keeps counts and no limit snapshot.
- `ContractSchemaSnapshotTest` covers the new record. Each guard is mutation-checked.

## Not proven until live

Add a docs/UNVERIFIED.md entry: the header names and the secondary-limit signals are from GitHub's documentation and
from `GitHubClient.failure`, not from a measured limit; no deployment has been refused by GitHub for a limit.
