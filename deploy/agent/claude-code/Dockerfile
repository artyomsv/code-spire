# The reference agent image for the Claude Code arm (harness reviews 3b, ADR-050).
#
# A copy of deploy/agent/codex/Dockerfile with four changes: the npm package, the harness label,
# CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC, and the licence labels. Build it with the script, which bakes in the model
# list:
#
#   ./deploy/agent/build-claude-code.sh
#
# This image holds NO credential. Claude Code runs only behind the per-run model proxy: the agent is
# given a placeholder key and the proxy's address, and the real Anthropic API key never enters this
# container. It pays with an API key only; a Claude subscription is never a path (docs/factory/
# AGENT-IMAGE-CONTRACT.md).
# Debian 13 (trixie), not 12 (bookworm): on 2026-11-24 Trivy reported about 120 HIGH and CRITICAL
# findings in this image on bookworm packages with no fix released for bookworm.
FROM node:22-trixie-slim

# ca-certificates is NOT optional: without it every TLS call fails "invalid peer certificate:
# UnknownIssuer". Behind the model proxy the agent speaks plain HTTP to spire-model:8080, but git and
# an unproxied run still need the trust store.
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends \
        ca-certificates git openssh-client \
    && rm -rf /var/lib/apt/lists/*

# Pinned. Every flag the adapter uses is read from this version's --help, and what it loads from a
# workspace is measured on this version (harness reviews 3b, Task 3, on 2.1.319). Raised to 2.1.345 (npm
# "stable") on 2026-12-15 after the same canaries were re-run on both versions against a local fake API
# (docs/UNVERIFIED.md, "Claude Code CLI 2.1.345"). Raised to 2.1.358 (npm "latest") on 2026-12-30, because 2.1.345
# and the "stable" 2.1.352 do not know Claude Opus 5.6 and Claude Sonnet 5.6; the canaries were re-run on 2.1.345 and
# 2.1.358 (docs/UNVERIFIED.md, "Claude Code CLI 2.1.358"). A CLI upgrade must re-run them.
RUN npm i -g @anthropic-ai/claude-code@2.1.358 && npm cache clean --force

# CI pushes this image to a PUBLIC package (ghcr.io/artyomsv/spire-agent-claude-code). The CLI above is
# "All rights reserved", under Anthropic's Commercial Terms, which say nothing about redistribution.
# Operator decision, 2026-11-15: publish it publicly, and if Anthropic asks for its removal we comply
# (delete the package and stop publishing it; LICENSING.md; ADR-032 as amended 2026-11-15).
#
# The source label is what links the package to this public repository, and a linked package is created
# public and may be pushed by the workflow's token; the licences label names both parts: the recipe and
# entrypoint (Apache-2.0, LICENSE) and the CLI, which has no SPDX identifier.
COPY LICENSE /usr/share/licenses/code-spire/
LABEL org.opencontainers.image.title="spire-agent-claude-code" \
      org.opencontainers.image.description="Code Spire reference agent image for Claude Code reviews" \
      org.opencontainers.image.source="https://github.com/artyomsv/code-spire" \
      org.opencontainers.image.licenses="Apache-2.0 AND LicenseRef-Anthropic-Commercial-Terms"

# The mount points exist, owned by the agent user, so a fresh named volume mounted there inherits
# that ownership; without this the volume is root's and the agent cannot write its own workspace.
RUN useradd -m -u 1001 -s /bin/bash agent \
    && mkdir -p /workspace /handoff \
    && chown 1001:1001 /workspace /handoff

COPY --chmod=755 spire-agent-entrypoint.sh /usr/local/bin/spire-agent-entrypoint

# The two DECLARED clauses of the image contract (docs/factory/AGENT-IMAGE-CONTRACT.md).
LABEL dev.codespire.agent.toolchain=node
LABEL dev.codespire.agent.harness=claude_code

# No dev.codespire.agent.models label, on purpose: the label is declared by the image contract, never
# required. Claude Code has no command that prints its models, so the orchestrator offers it the enabled
# Anthropic models of the model catalog (ai-catalog/v1/catalog.yaml) instead of a list baked in here.

USER 1001:1001
# CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC turns off the CLI's own update checks, telemetry and error
# reporting, so the only traffic a run makes is its model calls, which the model proxy sees.
ENV HOME=/home/agent \
    SPIRE_WORKSPACE=/workspace \
    SPIRE_HANDOFF=/handoff \
    CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1
WORKDIR /workspace

ENTRYPOINT ["/usr/local/bin/spire-agent-entrypoint"]
