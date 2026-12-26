#!/bin/sh
# Asks the run worker in this container to take no new work and to finish what it has, and waits for that.
# Usage: spire-drain <seconds>. The worker's side is WorkerDrain.java, and DrainRequests.java for the files.
# Exit: 0 nothing is left, 1 work is left (time over, or the worker said why), 2 no answer, 64 wrong use.
usage() {
    echo "usage: spire-drain <seconds>, a whole number from 1 to 99999" >&2
    exit 64
}

# Of the time since the host started: a clock that is set would change how long this waits.
seconds_up() {
    read -r up rest < /proc/uptime
    echo "${up%%.*}"
}

[ "$#" -eq 1 ] || usage
case "$1" in ''|0*|*[!0-9]*|??????*) usage ;; esac

dir=/tmp/spire-drain
answer_within=10

# The worker makes it at its start, for its own user alone. Another user who made it could answer for the worker.
if [ -L "$dir" ] || [ ! -d "$dir" ]; then
    echo "no run worker is ready in this container: it has not made $dir" >&2
    exit 2
fi
if [ ! -O "$dir" ]; then
    echo "$dir is not of the user that calls this; call it as the user of the run worker" >&2
    exit 2
fi

# A directory for this call alone, so no other call can answer it, or take its question back.
mine=$(mktemp -d "$dir/spire-drain.XXXXXX") || exit 2
# No name that the worker looks for: it would take the question of a call that is over.
over="$dir/.withdrawn-${mine##*/}"

# From where the end of this call is certain: a signal would replace it, also inside the trap below.
ignore_signals() {
    trap '' HUP INT QUIT TERM
}

# The rename first: from there on the worker finds no directory, so it knows that this call hears nothing any more. In one
# that is only being deleted it could still leave an answer that nobody reads. One that came before the rename counts,
# whatever ended this call: after "drained" the worker takes no permit any more, and somebody must know.
finish() {
    code=$?
    ignore_signals
    mv "$mine" "$over" 2>/dev/null
    last=$(cat "$over/answer" 2>/dev/null)
    rm -rf "$mine" "$over" 2>/dev/null
    if [ "$code" -ne 0 ] && [ "$last" = drained ]; then
        echo "the run worker has drained: nothing is left" >&2
        exit 0
    fi
    exit "$code"
}
trap finish EXIT
trap 'ignore_signals; exit 129' HUP
trap 'ignore_signals; exit 130' INT
trap 'ignore_signals; exit 131' QUIT
trap 'ignore_signals; exit 143' TERM

# One read: the worker puts the whole answer there at once, and never takes it back.
end_with_the_answer() {
    answer=$(cat "$mine/answer" 2>/dev/null) || return 0
    ignore_signals
    [ "$answer" = drained ] && exit 0
    echo "$answer" >&2
    exit 1
}

start=$(seconds_up)
touch "$mine/ask" || exit 2
while :; do
    end_with_the_answer
    if [ ! -d "$mine" ]; then
        echo "the run worker started again; it does not drain" >&2
        exit 2
    fi
    waited=$(( $(seconds_up) - start ))
    if [ ! -e "$mine/taken" ] && { [ "$waited" -ge "$answer_within" ] || [ "$waited" -ge "$1" ]; }; then
        # Else a worker that was only slow would drain later, when nobody expects it. The worker renames the same file, so
        # one of the two wins.
        if mv "$mine/ask" "$mine/withdrawn" 2>/dev/null || [ ! -e "$mine/taken" ]; then
            echo "the run worker did not answer; it is not asked any more" >&2
            exit 2
        fi
    fi
    if [ "$waited" -ge "$1" ]; then
        ignore_signals
        # The worker may have answered after the look above. After the rename it cannot, so this look is the last.
        mv "$mine" "$over" 2>/dev/null && mine="$over"
        end_with_the_answer
        echo "the run worker has not finished after $1 s; its log names what is left" >&2
        exit 1
    fi
    sleep 1
done
