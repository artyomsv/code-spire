---
paths: ["**/*.java", "**/*.ts", "**/*.tsx", "**/*.mjs"]
---
# Clean code (all languages)

Adapted from the operator's general clean-code rules. Size, parameter and nesting limits are in `.codespire`.

## Naming
- A name says what a thing is, not how it works: `remainingRetries`, not `r` or `count`.
- No abbreviations except well-known ones (`ID`, `URL`, `API`, `DTO`, `HTTP`, `UUID`).
- A boolean starts with `is`, `has`, `should` or `can`. A method or function starts with a verb.
- A collection has a plural name.

## Comments
- A comment says why, never what; the code says what.
- A `TODO` names its GitHub issue: `// TODO #123: ...`.
- No commented-out code. Git keeps the history.

## Error messages
- An error message says what went wrong and what to do, with the identifiers that locate it (expected against
  actual).
- It never echoes a value that could hold a secret or an email address.

## Structure
- Three or more identical lines in two or more places become one shared method, unless the shared version would be
  harder to read.
- Guard clauses and early returns instead of nested `if`/`else`.
- Ask the nearest collaborator, not a chain through several objects (`order.getShippingCity()`, not
  `order.getCustomer().getAddress().getCity()`).
- No environment-specific value (a URL, a host, a limit that differs per deployment) in code: read it from
  configuration.
