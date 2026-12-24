#!/usr/bin/env bash
#
# Builds the Codex agent image with JDK 25 (the stage java25 of codex/Dockerfile), with its model catalogue.
#
#   ./deploy/agent/build-codex-java25.sh [tag]        # default tag: spire-agent-codex-java25:latest
#
# The recipe is build-codex.sh; only the stage and the default tag differ.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
AGENT_TARGET=java25 exec bash "$HERE/build-codex.sh" "${1:-spire-agent-codex-java25:latest}"
