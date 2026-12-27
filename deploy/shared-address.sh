#!/bin/sh
# Refuses an address on which the broker and the database of a first Docker host must not open. compose.shared.yml runs it
# before it starts either of the two, so a wrong address opens no port. deploy/README.md, "A second Docker host", step 3.
#
#   shared-address.sh <the address that Compose uses> <deploy/.env>
#
# A value of the shell wins over the one in the file, and the firewall rules were made for the one in the file. So both must
# be the same. It cannot see the firewall: the guide has a check from a container for that.
#
# A value that is not an IPv4 address is never printed: a password pasted in the wrong place would be in the container's log.
set -eu

refuse() {
    printf 'REFUSED: %s\nNo port was opened. Correct SPIRE_SHARED_ADDRESS (deploy/README.md, "A second Docker host", step 3).\n' "$1" >&2
    exit 1
}

is_ipv4() {   # four numbers from 0 to 255, with no zero in front: some programs read 010 as 8
    case "$1" in '' | *[!0-9.]*) return 1 ;; esac
    whole="$1"
    old_ifs="$IFS"
    IFS=.
    # shellcheck disable=SC2086  # The split at each dot is what is wanted here.
    set -- $1
    IFS="$old_ifs"
    [ "$#" -eq 4 ] && [ "$1.$2.$3.$4" = "$whole" ] || return 1
    for number in "$@"; do
        case "$number" in '' | 0?* | ????*) return 1 ;; esac
        [ "$number" -le 255 ] || return 1
    done
}

is_private() {   # RFC 1918, and 100.64.0.0/10, which Tailscale and other VPNs use
    case "$1" in
        10.* | 192.168.*) return 0 ;;
        172.1[6-9].* | 172.2[0-9].* | 172.3[01].*) return 0 ;;
        100.6[4-9].* | 100.[7-9][0-9].* | 100.1[01][0-9].* | 100.12[0-7].*) return 0 ;;
        *) return 1 ;;
    esac
}

written_in() {   # the last line with the name counts, as for Compose
    tr -d '\r' < "$1" \
        | sed -n 's/^[[:space:]]*\(export[[:space:]]\{1,\}\)\{0,1\}SPIRE_SHARED_ADDRESS[[:space:]]*=[[:space:]]*//p' \
        | tail -n 1 | sed -e 's/[[:space:]]\{1,\}#.*$//' -e 's/[[:space:]]*$//' -e 's/^"\(.*\)"$/\1/' -e "s/^'\(.*\)'\$/\1/"
}

address="${1-}"
file="${2-}"
is_ipv4 "$address" || refuse "the value of SPIRE_SHARED_ADDRESS is not an IPv4 address."
is_private "$address" || refuse "$address is not an address of a private network."
[ -f "$file" ] && cat "$file" > /dev/null 2>&1 || refuse "deploy/.env cannot be read, so nothing shows that $address is the address in it."
written="$(written_in "$file")"
is_ipv4 "$written" || written="no IPv4 address for it"
[ "$written" = "$address" ] || refuse "Compose uses $address, and deploy/.env has $written. A value of your shell wins over the file: run \"unset SPIRE_SHARED_ADDRESS\"."
printf 'OK: the broker and the database open on %s only. The firewall rule of step 2 must name this address.\n' "$address"
