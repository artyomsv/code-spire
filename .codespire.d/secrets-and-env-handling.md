---
paths: ["**/*.java", "**/*.ts", "**/*.tsx", "**/*.js", "**/*.mjs", "**/*.sql", "**/application*.yml", "**/application*.yaml", "**/application*.properties", "**/.env.example", "deploy/**", "**/Dockerfile*", "**/*compose*.yml", ".github/workflows/**"]
blocking: true
---
# Secrets and environment variables

Adapted from the operator's secrets rules for this codebase. A break of a rule here can leak a credential, so this
file is blocking.

## Where secrets live
- No real secret in git: not in `.env`, `application*.yml`, compose files, Helm values, SQL, seed data or comments.
- No secret in an image layer (`ENV`, `ARG` or a copied `.env`).
- `.env.example` lists every variable a service reads, with an obvious placeholder (`CHANGE_ME`, `TEST-...`), never a
  real value. `.env.example` is the contract.

## No defaults
- A credential or an environment-specific value (a URL, a host, a quota) has no default. A missing value fails at
  start and names the variable.
- A Quarkus `${VAR}` with no default does not enforce presence when the target is an `Optional`: pair it with a
  startup refusal.
- A default is fine only for a tuning knob that is safe in every environment.

## Handling
- Never put a secret in a URL, a log line, an error message or an exception message.
- Base64 is encoding, not protection: never commit an encoded secret.
- A secret in a browser lives only in an `httpOnly`, `secure` cookie, never in `localStorage` or component state.
- A shell step in CI never echoes a secret.
