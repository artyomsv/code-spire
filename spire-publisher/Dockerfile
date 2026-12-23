# The publisher image: one JRE, the publisher distribution, and the two entrypoints a run unit
# names (RunUnitBuilder): `spire-clone` for the init container, `spire-publish` for the sidecar, and the
# sidecar variants for held, permitted and read-only (`spire-publish-none`) publication; `spire-handoff-store`,
# which puts a finished build in the build store; and the Kubernetes
# arm's own commands: `spire-seal`, `spire-fetch-closed`, the cluster self-check's `spire-listen` and the
# sign-in pod's `spire-courier`.
#
#   ./gradlew :spire-publisher:installDist && docker build -t spire-publisher:latest spire-publisher
#
# The context is this module directory; .dockerignore admits only the installed distribution and
# the launcher scripts, so no source, test or credential file can reach a layer. This image holds
# no credential of its own: both tokens are injected per run as environment.
FROM eclipse-temurin:25-jre-alpine

# Same two rules as the service images: close the base image's CVE backlog at build time, and run
# as a fixed non-root uid. The uid is the AGENT's (1001) on purpose — the init container populates
# /workspace and the agent must own what it wrote — and the mount points exist owned by it so a
# fresh named volume inherits that ownership rather than root's.
#
# APK_UPGRADE_BUST for the reason the root Dockerfile records at length: with no changing input this
# layer caches on the base image alone, so the upgrade runs once and then refreshes only when the
# base retags — the wait it exists to skip. docker.yml builds this image and passes github.run_id;
# a local build takes the default.
ARG APK_UPGRADE_BUST=local
RUN echo "apk upgrade for build ${APK_UPGRADE_BUST}" \
    && apk --no-cache upgrade \
    && adduser -D -u 1001 -h /home/spire spire \
    && mkdir -p /workspace /handoff \
    && chown 1001:1001 /workspace /handoff

# Published as ghcr.io/artyomsv/spire-publisher. The module's own licence, as the service images carry
# theirs (ADR-021): FSL-1.1-ALv2, the text the label declares.
LABEL org.opencontainers.image.title="spire-publisher" \
      org.opencontainers.image.description="Code Spire run-unit publisher: clones, gates and pushes a run's work" \
      org.opencontainers.image.source="https://github.com/artyomsv/code-spire" \
      org.opencontainers.image.licenses="FSL-1.1-ALv2"
COPY LICENSE /opt/spire-publisher/LICENSE

COPY build/install/spire-publisher/lib /opt/spire-publisher/lib
COPY --chmod=755 docker/spire-clone.sh /usr/local/bin/spire-clone
COPY --chmod=755 docker/spire-publish.sh /usr/local/bin/spire-publish
COPY --chmod=755 docker/spire-publish-held.sh /usr/local/bin/spire-publish-held
COPY --chmod=755 docker/spire-publish-permitted.sh /usr/local/bin/spire-publish-permitted
COPY --chmod=755 docker/spire-publish-none.sh /usr/local/bin/spire-publish-none
COPY --chmod=755 docker/spire-verify-prepare.sh /usr/local/bin/spire-verify-prepare
COPY --chmod=755 docker/spire-handoff-store.sh /usr/local/bin/spire-handoff-store
COPY --chmod=755 docker/spire-seal.sh /usr/local/bin/spire-seal
COPY --chmod=755 docker/spire-fetch-closed.sh /usr/local/bin/spire-fetch-closed
COPY --chmod=755 docker/spire-listen.sh /usr/local/bin/spire-listen
COPY --chmod=755 docker/spire-courier.sh /usr/local/bin/spire-courier

USER 1001:1001
ENV HOME=/home/spire
