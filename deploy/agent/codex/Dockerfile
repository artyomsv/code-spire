# The reference agent image for the Codex arm (docs/factory/RUN-TOPOLOGY.md §11).
#
# An operator builds the repository's own toolchain FROM this image; the entrypoint is what makes
# it a factory agent rather than a shell with Codex in it. Build from the deploy/agent context so
# the shared entrypoint is in reach:
#
#   docker build -f deploy/agent/codex/Dockerfile -t spire-agent-codex:latest deploy/agent
#
# Two images come from this file. The last stage is the agent itself, so the command above still builds it. The
# stage java25 is the same agent with a JDK, published as spire-agent-codex-java25 and built by build-codex-java25.sh:
#
#   docker build -f deploy/agent/codex/Dockerfile --target java25 -t spire-agent-codex-java25:latest deploy/agent
#
# One file, and not a second one FROM the published image: release.yml builds each image on its own runner, where
# the other image of the same version does not exist yet. Another toolchain is another stage and another matrix entry.
#
# This image holds NO credential. The model key is injected per run (OPENAI_API_KEY) and the git
# token never enters this container at all — `docker image history` and `docker inspect` on a run's
# agent container must show neither, and the runbook checks both.
# Debian 13 (trixie), not 12 (bookworm): on 2026-11-24 Trivy reported about 120 HIGH and CRITICAL
# findings in this image on bookworm packages with no fix released for bookworm.
FROM node:22-trixie-slim AS agent

# ca-certificates is NOT optional: without it every TLS call fails "invalid peer certificate:
# UnknownIssuer", and Codex retries silently rather than saying why.
#
# The upgrade takes the fixes Debian has released since the base image was tagged. Its layer must not be cached for
# ever, so the RUN echoes a value that differs per build (ApkUpgradeIsNotCachedTest); a build by hand sends none.
ARG APK_UPGRADE_BUST=local
RUN echo "package refresh: ${APK_UPGRADE_BUST}" \
    && apt-get update -qq && apt-get upgrade -y -qq && apt-get install -y -qq --no-install-recommends \
        ca-certificates git openssh-client \
    && rm -rf /var/lib/apt/lists/*

# Pinned. The event parser was first measured on 0.146.0 (RUN-TOPOLOGY §10); raised to 0.156.1 on
# 2026-09-23 because the model list is read from this CLI, and 0.146.0 predates the gpt-6 models. Raised
# to 0.174.0 on 2026-12-07 for the same reason: 0.156.1 predates gpt-6.1-sol, gpt-6.1-terra, gpt-6.2-sol
# and gpt-6.2-astra. On 0.174.0 `codex exec --help` and `codex login --help` keep every flag the adapter
# passes (0.174.0 only adds flags), and every `-c` key it sets is in the binary; the --json event shape
# and the model proxy's paths are re-proved by the next paid run (UNVERIFIED section B). Raised to 0.177.4
# on 2026-12-15: 0.174.0 predates gpt-6.3-astra ("Model metadata for `gpt-6.3-astra` not found"). Checked
# on 0.177.4 with no paid call: every flag and `-c` key the adapter passes is accepted, a key run's provider
# posts to /v1/responses with the placeholder, a failed (401) run's --json event types and turn.failed
# message match 0.174.0's (a real answer's events and usage buckets are not yet seen, UNVERIFIED section B),
# and project_doc_max_bytes=0 still keeps a branch's AGENTS.md out of the request. Raised to 0.180.0 on 2026-12-30 for
# its bug fixes; its model list is the same as 0.177.4's. Checked the same way, with no paid call, on both versions
# (docs/UNVERIFIED.md, "Codex CLI 0.180.0"): a seat run gained one call, which the adapter switches off.
RUN npm i -g @openai/codex@0.180.0 && npm cache clean --force

# The image is published (ghcr.io/artyomsv/spire-agent-codex), so it carries the licence of everything
# Code Spire wrote into it (LICENSE: Apache-2.0) and the Codex CLI's notice (codex/NOTICE: Apache-2.0,
# ADR-032 as amended 2026-11-14). Whatever licence files the npm package itself ships are copied beside
# them; the loop copies what exists rather than naming files, because which of LICENSE and NOTICE the
# package carries is the vendor's packaging choice, and a missing one must not break the build when
# codex/NOTICE already says where the full Apache text is.
COPY LICENSE codex/NOTICE /usr/share/licenses/code-spire/
RUN mkdir -p /usr/share/licenses/openai-codex \
    && for f in "$(npm root -g)"/@openai/codex/LICENSE* "$(npm root -g)"/@openai/codex/NOTICE*; do \
         if [ -f "$f" ]; then cp "$f" /usr/share/licenses/openai-codex/; fi; \
       done

LABEL org.opencontainers.image.title="spire-agent-codex" \
      org.opencontainers.image.description="Code Spire reference agent image: the Codex CLI and the factory entrypoint" \
      org.opencontainers.image.source="https://github.com/artyomsv/code-spire" \
      org.opencontainers.image.licenses="Apache-2.0"

# The mount points exist, owned by the agent user, so a fresh named volume mounted there inherits
# that ownership; without this the volume is root's and the agent cannot write its own workspace.
RUN useradd -m -u 1001 -s /bin/bash agent \
    && mkdir -p /workspace /handoff \
    && chown 1001:1001 /workspace /handoff

COPY --chmod=755 spire-agent-entrypoint.sh /usr/local/bin/spire-agent-entrypoint

# The two DECLARED clauses of the image contract (docs/factory/AGENT-IMAGE-CONTRACT.md).
# Declarations, not proofs: `spire-agent-image verify` reports them under a heading that says it
# did not check them. Present here because the reference image should demonstrate the half of the
# report FR-F13 is mostly about — without them it prints "(no label)" twice, and the contract
# claimed otherwise.
LABEL dev.codespire.agent.toolchain=node
LABEL dev.codespire.agent.harness=codex

# The models THIS image's harness can run, and the thinking levels each one allows, as base64 of a
# trimmed `codex debug models`. The build script deploy/agent/build-codex.sh produces it; building
# this Dockerfile by hand leaves it empty, and the factory then has no model list for the image.
#
# WHY A LABEL. The alternative is running the image to ask it, which on Kubernetes means scheduling a
# pod to fill in a dropdown -- a capability that does not exist yet and would be written twice. Image
# metadata is the one thing every runtime must already be able to read, since it cannot pull otherwise.
#
# WHY IT CANNOT DRIFT. The value is generated FROM the binary in this image, during this build, and
# sealed into the same artifact. A new CLI version yields a new image and a new label; they ship or
# fail together.
#
# WHY BASE64. The trimmed value is JSON, and a raw JSON string would have to survive a Dockerfile, a
# shell, `docker inspect` output and a Kubernetes manifest without a quote being eaten anywhere.
# Base64 is [A-Za-z0-9+/=] and survives all four. `spire-agent-image verify` prints it decoded.
#
# An ARG, because a LABEL cannot read a RUN's output: the value must exist before the build that
# carries it. Declared here, after the heavy layers, so the second pass reuses the whole cache.
ARG AGENT_MODELS=""
LABEL dev.codespire.agent.models=$AGENT_MODELS

USER 1001:1001
ENV HOME=/home/agent \
    SPIRE_WORKSPACE=/workspace \
    SPIRE_HANDOFF=/handoff
WORKDIR /workspace

ENTRYPOINT ["/usr/local/bin/spire-agent-entrypoint"]

# The agent with a JDK: a plan step can compile and test what it wrote, and the check commands of the build run in the
# same image. Gradle and Maven are NOT here: a repository brings its own version through its wrapper, and a second one
# in the image would hide a broken wrapper. What a wrapper needs beside a JDK is here: a downloader and unzip.
FROM agent AS java25

USER 0:0
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends curl unzip \
    && rm -rf /var/lib/apt/lists/*

COPY --from=eclipse-temurin:25-jdk /opt/java/openjdk /opt/java/openjdk
# Links and not a longer PATH: a harness starts login shells, and Debian's /etc/profile replaces PATH there.
RUN ln -s /opt/java/openjdk/bin/* /usr/local/bin/ \
    && java -version && javac -version
COPY codex/NOTICE-java25 /usr/share/licenses/code-spire/

LABEL org.opencontainers.image.title="spire-agent-codex-java25" \
      org.opencontainers.image.description="Code Spire reference agent image: the Codex CLI, the factory entrypoint and JDK 25" \
      org.opencontainers.image.licenses="Apache-2.0 AND GPL-2.0-only WITH Classpath-exception-2.0"
LABEL dev.codespire.agent.toolchain=java25

ENV JAVA_HOME=/opt/java/openjdk
USER 1001:1001

# Last, so that a build with no --target is the agent without a toolchain.
FROM agent
