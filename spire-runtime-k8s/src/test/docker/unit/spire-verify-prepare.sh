#!/bin/sh
# A stand-in for spire-verify-prepare, for VerifyIT. The real one clones from a forge over HTTPS, which the test cluster
# has not; its own work is tested against a real git origin in spire-publisher (VerifyPrepareTest). This one proves what
# only a cluster can show: what the prepare pod can see and reach, and that the two pods share one claim in turn.
# It fails when its pod is not what a prepare pod must be, so a prepared checkpoint is the proof.
[ -n "$TEST_CLONE" ] || { echo "TEST-no-credential"; exit 1; }
touch /handoff/forged 2>/dev/null && { echo "TEST-handoff-is-writable"; exit 1; }
nslookup kubernetes.default.svc.cluster.local >/dev/null 2>&1 || { echo "TEST-no-dns"; exit 1; }
# Exit 3 is the real program's "checkpoint missing".
[ -f /handoff/work ] || { echo "TEST-no-checkpoint"; exit 3; }
# The claim's root belongs to root, so git needs the tree named safe, as the checks do.
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=safe.directory GIT_CONFIG_VALUE_0=/workspace
cd /workspace || exit 1
git init -q . || exit 1
cp /handoff/work ./work || exit 1
git add work || exit 1
git -c user.name=TEST -c user.email=TEST@test.invalid commit -q -m TEST-checkpoint || exit 1
echo "{\"event\":\"prepared\",\"head\":\"$(git rev-parse HEAD)\"}"
