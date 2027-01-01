# Licensing

Code Spire is **source-available, not open source**, and deliberately split: the
libraries you build *against* are Apache-2.0, the services you *run* are FSL.

> **On the name:** "Code Spire" is a working name and the product may ship under
> a different one. This has no bearing on the terms below — the licence grants
> run from the copyright holder, Artjoms Stukans, not from the project name, so a
> rename changes branding and nothing else. The `LICENSE` files identify modules
> by their current directory names for convenience only.

## The map

| Module | License | Why |
|---|---|---|
| `spire-contract` | Apache-2.0 | The plugin SPI. Every third-party adapter compiles against it. |
| `spire-diff` | Apache-2.0 | Plugin-facing (adapters build `FilePatch`) and credits PR-Agent as prior art — see [NOTICE](NOTICE). |
| `spire-encryption` | Apache-2.0 | Generic Tink wrapper, `byte[]`-in/`byte[]`-out. No product value on its own. |
| `spire-scm-bitbucket` | Apache-2.0 | Reference SCM adapter — the worked example a plugin author copies. |
| `spire-scm-github` | Apache-2.0 | Same. |
| `spire-scm-gitlab` | Apache-2.0 | Same. |
| `spire-http` | Apache-2.0 | Shared pinned-redirect JSON client every context adapter builds on. No product value on its own. |
| `spire-object-store` | Apache-2.0 | A small client for one S3-compatible bucket. No product value on its own. |
| `spire-context-jira` | Apache-2.0 | Reference context provider. |
| `spire-context-confluence` | Apache-2.0 | Same. |
| `spire-context-github` | Apache-2.0 | Same. |
| `spire-context-gitlab` | Apache-2.0 | Same. |
| `spire-context-code` | Apache-2.0 | Repository code context provider (ADR-026). |
| `spire-llm` | Apache-2.0 | Reference LLM provider. |
| `spire-llm-catalog` | Apache-2.0 | The public LLM model catalog's format, parser and validator. |
| `spire-check-tools` | Apache-2.0 | The catalog of check tools and the rules for a list of tools. |
| `spire-image-store` | Apache-2.0 | Makes a check image from published layers and saves it in an image registry. |
| `spire-worksource` | Apache-2.0 | The tracker work-source SPI and transient evidence types. |
| `spire-worksource-github` | Apache-2.0 | Reference GitHub issue work source and signed control-fact ingress. |
| `spire-worksource-jira` | Apache-2.0 | Reference Jira ticket work source with separate write facade. |
| `spire-worksource-gitlab` | Apache-2.0 | Reference GitLab ticket work source with separate write facade. |
| `spire-harness` | Apache-2.0 | The agent-execution SPI. Every harness arm compiles against it (ADR-030). |
| `spire-harness-codex` | Apache-2.0 | Reference harness arm — the worked example a second arm copies. |
| `spire-harness-claude-code` | Apache-2.0 | Harness arm for Claude Code: review runs only, behind the model proxy, paid with an API key. Its image is published publicly, though the CLI is Anthropic's (see "Published images"). |
| `spire-secrets` | Apache-2.0 | One credential scrubber, for every process that writes a failure message a human reads, and the rule for which network address a store may have. JDK-only ON PURPOSE: the run worker must not inherit a git library to obtain it. |
| `spire-workspace` | Apache-2.0 | The publisher's git library: bare clone, bundle fetch, diff, gated push. |
| `spire-runtime` | Apache-2.0 | The run-placement SPI. Every runtime arm implements it (ADR-039). |
| `spire-runtime-docker` | Apache-2.0 | Reference runtime arm — the three-container unit on a Docker daemon. |
| `spire-runtime-k8s` | Apache-2.0 | Kubernetes runtime arm — a review unit as two pods under default-deny network policy. |
| `spire-agent-image` | Apache-2.0 | Conformance checker for the published agent-image contract. The contract is published for ANY image to satisfy, and a contract whose checker a third party may not run is not much of a contract. |
| `spire-arch` | Apache-2.0 | Build-time architecture check (ADR-020). Tooling, not product. |
| `deploy/agent` | Apache-2.0 | The reference agent image recipes and their shared entrypoint. They are reference implementations of the published agent-image contract, which any image may satisfy, so they take the reference adapters' licence. The harness CLIs they install keep their vendors' terms — see "Published images" below. |
| `deploy/egress` | Apache-2.0 | The run unit's egress proxy recipe: tinyproxy (GPL-2.0, from the Alpine index, unmodified) and one configuration line. No product logic, so nothing the FSL protects. |
| `deploy/tools` | Apache-2.0 | The recipes of the check tool images. They only unpack a vendor's archive, so nothing the FSL protects. Each tool keeps its own licence (see "Published images"). |
| **`spire-gateway`** | **FSL-1.1-ALv2** | Deployable service. |
| **`spire-orchestrator`** | **FSL-1.1-ALv2** | Deployable service — the deciders, sagas, event store and dashboard. This is the product. |
| **`spire-review-worker`** | **FSL-1.1-ALv2** | Deployable service. |
| **`spire-publisher`** | **FSL-1.1-ALv2** | Deployable: the sidecar that gates and pushes. The only part of a run unit holding a write credential. |
| **`spire-model-proxy`** | **FSL-1.1-ALv2** | Deployable: the run unit's model proxy. It injects the run's model credential, so the agent holds only a placeholder. |
| **`spire-run-worker`** | **FSL-1.1-ALv2** | Deployable service: dispatches run units and reports results. |
| **`spire-ui`** | **FSL-1.1-ALv2** | The dashboard front end. |
| **`spire-e2e`** | **FSL-1.1-ALv2** | Tests only, and they drive the deployables end to end. It ships no reusable surface a plugin author could build against, so the permissive case does not apply. |
| **`spire-review-eval`** | **FSL-1.1-ALv2** | The API replay of the review evaluation, run by a manual CI job. It runs the review worker's own classes, so it takes their licence; nothing ships from it. |

Full texts: [`LICENSE`](LICENSE) (FSL-1.1-ALv2) and
[`licenses/Apache-2.0.txt`](licenses/Apache-2.0.txt).

## Published images

docker.yml publishes every image to `ghcr.io/artyomsv/`. Each carries the
`org.opencontainers.image.licenses` label and the LICENSE of the Code Spire code
inside it: the services, the dashboard, `spire-publisher` and `spire-model-proxy`
are FSL-1.1-ALv2; `spire-egress-proxy`, `spire-agent-codex` and the Code Spire files in
`spire-agent-codex-java25` are Apache-2.0.

The agent images also hold a third-party harness CLI, and they are
treated differently (ADR-032, amended 2026-11-14 and 2026-11-15):

| Image | Harness licence | Published |
|---|---|---|
| `spire-agent-codex` | `@openai/codex`, Apache-2.0 | **Public**, with the CLI's notice in `/usr/share/licenses/` (`deploy/agent/codex/NOTICE`). |
| `spire-agent-codex-java25` | The same CLI, and Eclipse Temurin JDK 25, unmodified, GPL-2.0 with the Classpath Exception | **Public**, with both notices in `/usr/share/licenses/` (`deploy/agent/codex/NOTICE-java25`) and the JDK's own in `/opt/java/openjdk/legal`. |
| `spire-agent-claude-code` | `@anthropic-ai/claude-code`, "All rights reserved", Anthropic's Commercial Terms | **Public**, by operator decision (2026-11-15), with the source label linking it to this repository. Those terms do not address redistribution and Anthropic has not given written permission; if Anthropic asks for its removal, the package is removed. Anyone can also build it from the recipe with `deploy/agent/build-claude-code.sh`. |

The check tool images (`deploy/tools`, published by the workflow `tools`) hold no Code Spire code
except the licence file in the base. `spire-check-base` is Debian with packages of its own index, and
each `spire-tool-<tool>` is one tool as its vendor publishes it, under the vendor's licence:

| Image | Licence | Source code |
|---|---|---|
| `spire-tool-jdk` | GPL-2.0 with the Classpath Exception (Eclipse Temurin) | <https://github.com/adoptium/jdk17u>, [jdk21u](https://github.com/adoptium/jdk21u), [jdk25u](https://github.com/adoptium/jdk25u), and a source archive beside each binary at `adoptium/temurin<version>-binaries` |
| `spire-tool-graalvm` | GPL-2.0 with the Classpath Exception (GraalVM Community) | <https://github.com/oracle/graal/tree/jdk-21.0.2> |
| `spire-tool-maven`, `spire-tool-gradle`, `spire-tool-kotlin` | Apache-2.0 | <https://github.com/apache/maven>, <https://github.com/gradle/gradle>, <https://github.com/JetBrains/kotlin> |
| `spire-tool-node`, `spire-tool-pnpm` | MIT | <https://github.com/nodejs/node>, <https://github.com/pnpm/pnpm> |
| `spire-tool-yarn` | BSD-2-Clause | <https://github.com/yarnpkg/berry> |

The licence and notice files of each tool are inside its image, below
`/opt/spire/tools/<tool>/<version>`, and the build fails without them. A tool whose licence forbids
redistribution is not published.

## What FSL-1.1-ALv2 lets you do

FSL permits everything except **competing use**. In plain terms:

| You want to… | Allowed? |
|---|---|
| Self-host Code Spire and review your company's PRs | **Yes** — "internal use and access" is an explicitly named Permitted Purpose, including commercial companies |
| Fork it, modify it, run your fork | **Yes** |
| Use it in teaching or research (non-commercial) | **Yes** |
| Run it for a client as part of consulting you provide | **Yes** — named Permitted Purpose |
| Sell a hosted "AI code review" SaaS built on it | **No** |
| Bundle it into a commercial product that substitutes for it | **No** |

**Every version becomes Apache-2.0 two years after it is published.** That grant
is irrevocable and is made up front, in the license itself — nothing has to be
re-decided later, and no per-release date has to be stamped.

The plugin surface is not restricted at all: you can write and ship an SCM
adapter, context provider or LLM provider against the Apache-2.0 modules under
any license you like, including a proprietary one.

## Why the split

Design pillar #2 is *plugin-first: add a capability without touching the core.*
That promise is only credible if the thing you extend is genuinely open. So the
SPI and every reference adapter stay Apache-2.0, and the restriction lands only
on the deployables — which is also where the actual engineering value sits (the
event-driven pipeline, reconciliation, the conversation loop).

The dependency direction already supports this and must stay that way:

```
Apache-2.0 libraries  ←──depend-on──  FSL services      ✔ permissive flows into restrictive
Apache-2.0 libraries  ──depend-on──→  FSL services      ✘ never
```

No Apache-2.0 module currently depends on a service module. Keep it so — if a
library ever needs something from a service, the code moves down into a library,
not the other way round.

## Prior versions

Everything published before this change was released under Apache-2.0, and that
grant is irrevocable for those versions. Tag `v0.1.0-apache` marks the last
Apache-2.0-only commit of the full tree.

## Contributions

Contributions are accepted under the same terms as the module they touch — see
[CONTRIBUTING.md](CONTRIBUTING.md). A sign-off is required so the project can
keep offering the dual arrangement.

## Not legal advice

This page explains intent. The license files govern. If your use is near the
line, read [`LICENSE`](LICENSE) and ask your own counsel.
