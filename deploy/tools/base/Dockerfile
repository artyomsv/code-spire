# The base of every check image. The application puts the layers of the picked tools on it, without a build
# (docs/superpowers/specs/2026-12-30-verify-tool-blocks-design.md, "The tools").
#
#   bash deploy/tools/tools.sh make base
#
# It holds no tool, no agent and no credential. Do not add a tool: a tool is a block of its own.
FROM debian:trixie-20261218-slim@sha256:faa19aad47c2bab02ff384beff2e98af8a452d6a089015a639b502e123d48979

# The upgrade takes the fixes Debian has released since the base image was tagged. Its layer must not be cached for
# ever, so the RUN echoes a value that differs per build (ApkUpgradeIsNotCachedTest); a build by hand sends none.
#
# libatomic1 is no tool: pnpm 11 does not start without it, and pnpm downloads that version when a repository pins it.
#
# Checks run as user 1001 and cannot gain a right, so nothing here needs setuid or setgid: the last line removes both.
ARG APK_UPGRADE_BUST=local
RUN echo "package refresh: ${APK_UPGRADE_BUST}" \
    && apt-get update -qq && apt-get upgrade -y -qq && apt-get install -y -qq --no-install-recommends \
        ca-certificates curl git libatomic1 unzip \
    && rm -rf /var/lib/apt/lists/* /var/log/apt /var/log/dpkg.log \
    && useradd --uid 1001 --user-group --create-home --shell /bin/sh check \
    && install -d -m 755 /opt/spire /opt/spire/tools \
    && install -d -m 755 -o 1001 -g 1001 /opt/spire/cache \
    && find / -xdev -type f -perm /6000 -exec chmod a-s {} +

COPY LICENSE /usr/share/licenses/code-spire/LICENSE

# Where each tool keeps the libraries it downloads. They are set here and not in a block, so that a repository's own
# ./mvnw and ./gradlew use them too. README.md, "The library folders", says what was measured.
# LANG: without it Java 17 and older read source files as ASCII.
ENV LANG=C.UTF-8 \
    MAVEN_ARGS=-Dmaven.repo.local=/opt/spire/cache/maven \
    MAVEN_OPTS=-Dmaven.repo.local=/opt/spire/cache/maven \
    GRADLE_USER_HOME=/opt/spire/cache/gradle \
    npm_config_cache=/opt/spire/cache/npm \
    YARN_GLOBAL_FOLDER=/opt/spire/cache/yarn \
    npm_config_store_dir=/opt/spire/cache/pnpm \
    pnpm_config_store_dir=/opt/spire/cache/pnpm

LABEL org.opencontainers.image.title="spire-check-base" \
      org.opencontainers.image.description="The base of a check image: Debian slim with git, curl and unzip" \
      org.opencontainers.image.source="https://github.com/artyomsv/code-spire" \
      org.opencontainers.image.licenses="Apache-2.0"

USER 1001:1001
