#!/bin/sh
# Puts a finished build in the build store: one bundle, encrypted here, sent to one signed link (HandoffStoreMain).
exec java -cp '/opt/spire-publisher/lib/*' dev.codespire.publisher.HandoffStoreMain "$@"
