#!/bin/sh
# Asks the run worker in this container to take no new work and to finish what it has, and waits for that.
# Usage: spire-drain <seconds>. The worker's side is WorkerDrain.java.
# Exit: 0 nothing is left, 1 work is left (time over, or the worker ended the drain), 2 no answer, 64 wrong use.
case "${1:-}" in ''|*[!0-9]*) echo "usage: spire-drain <seconds>" >&2; exit 64 ;; esac

dir="${SPIRE_DRAIN_DIR:-/tmp}"
answer_within=10

end_when_answered() {
    [ -e "$dir/spire-drained" ] || return 0
    # A text says why the drain ended with work left.
    [ -s "$dir/spire-drained" ] || exit 0
    cat "$dir/spire-drained" >&2
    exit 1
}

end_when_answered
start=$(date +%s)
: > "$dir/spire-drain" || exit 2
while :; do
    end_when_answered
    waited=$(( $(date +%s) - start ))
    if [ ! -e "$dir/spire-draining" ] && { [ "$waited" -ge "$answer_within" ] || [ "$waited" -ge "$1" ]; }; then
        # Else a worker that was only slow would drain later, when nobody expects it.
        rm -f "$dir/spire-drain"
        echo "the run worker did not answer; it is not asked any more" >&2
        exit 2
    fi
    if [ "$waited" -ge "$1" ]; then
        echo "the run worker still has work after $1 s; its log names it" >&2
        exit 1
    fi
    sleep 1
done
