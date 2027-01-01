# One tool version as one layer: the recipe for every tool that is only an archive to unpack (tools.json, "recipe").
#
#   bash deploy/tools/tools.sh make jdk21
#
# The build fails when the archive has another SHA-256 than tools.json says. The published image has one COPY and nothing
# else, so it is one layer, and the application can put that layer on the base image without a build.
FROM alpine:3.25.1@sha256:deacde40308b959536d03736c06b3d40e090189155a25fe244ec5c606cf9dc2e AS unpack
ARG TOOL
ARG VERSION
ARG URL
ARG SHA256
ADD --checksum=sha256:${SHA256} ${URL} /archive
COPY unpack.sh /unpack.sh
RUN sh /unpack.sh /archive "/block/opt/spire/tools/${TOOL}/${VERSION}"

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
