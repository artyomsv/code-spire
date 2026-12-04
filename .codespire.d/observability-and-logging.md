---
paths: ["**/*.java", "**/application*.yml", "**/application*.yaml", "**/application*.properties"]
---
# Observability and logging

Adapted from the operator's logging rules for this codebase: Quarkus services logging through
`org.jboss.logging.Logger`.

## Never log
- A token, key, password, session cookie, webhook secret or OAuth refresh token, and nothing that embeds one (a URL
  with a credential, a raw request or response body from an authenticated call).
- An email address. A person is logged by their stable provider id.
- A diff, a finding's message or suggestion, or retrieved context: they are sensitive and encrypted at rest.

## Levels
- `DEBUG` for detail used while investigating; never `INFO` inside a loop over items.
- `INFO` for one business-meaningful event per message or request: a review started, a run finished.
- `WARN` for a recoverable problem someone should see; it implies an action.
- `ERROR` for a failure that loses a result or a message. An expected outcome (a 404 on a lookup) is not an error.
- An `ERROR` or `WARN` about an exception passes the exception itself (`LOG.errorf(e, ...)`), not only
  `e.getMessage()`.
- One event, one log line: not an `ERROR` followed by a `WARN` for the same failure.

## Shape
- A log line names the identifiers that find the work: the review id, the run id, the round. Use the formatted
  overloads (`infof`, `debugf`) instead of string concatenation.
- No `System.out` or `System.err` in production code.
- A metric tag is a small enum (status, kind, provider type), never an unbounded value such as a review id or a
  repository name.
