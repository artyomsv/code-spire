#!/bin/sh
# A stand-in for the publishers that run after the agent, for PushingUnitIT and HeldBuildIT: it says what its pod can see
# and reach. The real ones need a forge; their own work is tested against a real git origin in spire-publisher
# (EndedHandoffTest, EndedGateTest, HeldPublicationTest). The image has it under each publisher's name.
echo "TEST-command $(basename "$0")"
echo "TEST-arguments $*"
echo "TEST-handoff $(cat /handoff/work 2>/dev/null)"
[ -n "$TEST_WRITE" ] && echo "TEST-credential present"
touch /handoff/forged 2>/dev/null && echo "TEST-handoff-is-writable"
nslookup kubernetes.default.svc.cluster.local >/dev/null 2>&1 && echo "TEST-dns reached"
exit 0
