# Yarn as one layer: ../archive/Dockerfile, and what the npm package does not hold. That is its licence, and the two
# commands, which npm makes as links to yarn.js when it installs the package.
FROM alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e AS unpack
ARG TOOL
ARG VERSION
ARG URL
ARG SHA256
ADD --checksum=sha256:${SHA256} ${URL} /archive
COPY unpack.sh /unpack.sh
RUN sh /unpack.sh /archive "/block/opt/spire/tools/${TOOL}/${VERSION}"
COPY yarn/LICENSE.md /LICENSE.md
RUN cd "/block/opt/spire/tools/${TOOL}/${VERSION}" \
    && install -m 644 /LICENSE.md LICENSE.md \
    && ln -sf yarn.js bin/yarn && ln -sf yarn.js bin/yarnpkg

FROM scratch
ARG TOOL
ARG VERSION
ARG LICENCE
COPY --from=unpack /block/ /
LABEL org.opencontainers.image.title="spire-tool-${TOOL}" \
      org.opencontainers.image.description="One check tool as one layer: ${TOOL} ${VERSION}" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.source="https://github.com/artyomsv/code-spire" \
      org.opencontainers.image.licenses="${LICENCE}"
