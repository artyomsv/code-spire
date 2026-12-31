#!/usr/bin/env bash
# Checks that an image is a tool block, and runs the tools of a stack of blocks.
#
#   check-block.sh <id> <image>                       the layer rules, for one tool of tools.json
#   check-block.sh --stacked <base> <id>=<image>...   put the blocks on the base, run the smoke command of the last one
#   check-block.sh --wrapper <base> <id>=<image>...   the same stack, and ./mvnw -version of wrapper-test/ (needs the internet)
#   check-block.sh --self-test                        the layer rules, against one bad layer for each rule and a good one
#
# The application copies the layer of a block onto the base image, and nothing looks at it again. So the rules are
# checked here, on the layer itself as `docker save` gives it, and not in a container, where the rest of an image can
# hide an entry. Each refusal starts with the name of its rule:
#
#   layers      the image is not exactly one layer
#   outside     an entry, or the target of a hard link, is outside /opt/spire/tools/<tool>/<version>
#   parent      a parent folder is not a folder of root with mode 755
#   whiteout    the entry would delete a file of a layer below
#   device      the entry is not a file, a folder or a link
#   setuid      setgid
#   owner       the entry is not of root
#   unreadable  user 1001 cannot read or run it
#   writable    user 1001 can write to it
#   link        a symbolic link leaves the folder
#   licence     a licence file that tools.json names is not in the block
#
# Needs docker, jq and GNU tar.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tools_json="$here/tools.json"
self_test_image="debian:trixie-20261218-slim@sha256:faa19aad47c2bab02ff384beff2e98af8a452d6a089015a639b502e123d48979"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

fail() { echo "check-block: $*" >&2; exit 1; }

# jq on Windows ends its lines with CR LF.
jqr() { jq -r "$@" | tr -d '\r'; }

# One field of one tool; a list gives one line for each value.
field() {
  local value
  value="$(jqr --arg id "$1" ".tools[] | select(.id == \$id) | $2" < "$tools_json")"
  [ -n "$value" ] || fail "tools.json has no '$1' with $2"
  printf '%s\n' "$value"
}

# The rules, over the names (tar -t) and the lines (tar -tv) of one layer. Two lists, because a name can hold " -> ":
# the name says where the target begins.
layer_rules='
function bad(rule, what) { print rule ": " what; found = 1 }
function climbs(path) { return ("/" path "/") ~ /\/\.\.\// }
FNR == NR { names[FNR] = $0; count = FNR; next }
{
  name = names[FNR]
  if (!match($0, /^[^ ]+ +[0-9]+\/[0-9]+ +[0-9,]+ [0-9-]+ [0-9:]+ /)) { bad("outside", "a line that cannot be read: " $0); next }
  mode = $1; owner = $2; type = substr(mode, 1, 1)
  rest = substr($0, RLENGTH + 1)
  if (substr(rest, 1, length(name)) != name) { bad("outside", "a name that cannot be read: " $0); next }
  target = substr(rest, length(name) + 1)

  path = name; sub(/^\.\//, "", path); sub(/\/$/, "", path)
  if (path == "" || path == ".") path = "."
  if (path in parents) {
    if (type != "d" || owner != "0/0" || mode != "drwxr-xr-x") bad("parent", path " is " mode " " owner)
    next
  }
  if (climbs(path) || (path != folder && index(path, folder "/") != 1)) { bad("outside", path); next }
  if (path == folder && type != "d") { bad("outside", path " is not a folder"); next }
  seen[path] = 1

  base = path; sub(/.*\//, "", base)
  if (base ~ /^\.wh\./) { bad("whiteout", path); next }
  if (type !~ /^[-dlh]$/) { bad("device", path " is " mode); next }
  if (owner != "0/0") bad("owner", path " is of " owner)
  if (type == "l") {
    sub(/^ -> /, "", target)
    if (!stays(path, target)) bad("link", path " -> " target)
    next
  }
  if (substr(mode, 4, 1) ~ /[sS]/) bad("setuid", path)
  if (substr(mode, 7, 1) ~ /[sS]/) bad("setgid", path)
  runs = substr(mode, 4, 1) ~ /[xs]/ || type == "d"
  if (substr(mode, 8, 1) != "r" || (runs && substr(mode, 10, 1) !~ /[xt]/)) bad("unreadable", path " is " mode)
  if (substr(mode, 9, 1) == "w") bad("writable", path " is " mode)
  if (type == "h") {
    sub(/^ link to /, "", target); sub(/^\.\//, "", target)
    if (climbs(target) || index(target, folder "/") != 1) bad("outside", path " is a hard link to " target)
  }
}
# A target may climb only at its start: "x/.." can leave the folder when x is itself a link.
function stays(path, target,    parts, n, i, depth, up) {
  if (target ~ /^\//) return !climbs(target) && (target == "/" folder || index(target, "/" folder "/") == 1)
  up = 0
  while (target ~ /^\.\.?(\/|$)/) {
    if (target ~ /^\.\./) up++
    if (!sub(/^\.\.?\/+/, "", target)) target = ""
  }
  if (climbs(target)) return 0
  depth = split(substr(path, length(folder) + 2), parts, "/") - 1
  return up <= depth
}
BEGIN {
  parents["opt"]; parents["opt/spire"]; parents["opt/spire/tools"]; parents["opt/spire/tools/" tool]
  folder = "opt/spire/tools/" tool "/" version
}
END {
  if (FNR != count) bad("outside", "the two lists of the layer differ")
  n = split(licences, wanted, "\n")
  for (i = 1; i <= n; i++) if (!((folder "/" wanted[i]) in seen)) bad("licence", wanted[i] " is not in the block")
  exit found
}'

# check_saved <folder with an unpacked docker save> <tool> <version> <licence files, one per line>
check_saved() {
  local dir="$1" count layer
  count="$(jqr '.[0].Layers | length' < "$dir/manifest.json")"
  if [ "$count" != 1 ]; then echo "layers: the image has $count layers"; return 1; fi
  layer="$dir/$(jqr '.[0].Layers[0]' < "$dir/manifest.json")"
  tar -P --quoting-style=escape -tf "$layer" > "$dir/names"
  tar -P --quoting-style=escape --numeric-owner -tvf "$layer" > "$dir/lines"
  awk -v tool="$2" -v version="$3" -v licences="$4" "$layer_rules" "$dir/names" "$dir/lines"
}

check_image() {
  local id="$1" image="$2" tool version licences
  tool="$(field "$id" .tool)"; version="$(field "$id" .version)"; licences="$(field "$id" '.licenceFiles[]')"
  mkdir "$work/image"
  docker save "$image" | tar -x -C "$work/image"
  check_saved "$work/image" "$tool" "$version" "$licences" > "$work/found" \
    || { head -20 "$work/found" >&2; fail "$image is not a good block for $id"; }
  echo "check-block: $id is one layer with $(wc -l < "$work/image/names" | tr -d ' ') entries, all below /opt/spire/tools/$tool/$version"
}

# stack <tag> <base> <id>=<image>...: the layers of the blocks on the base, with no build, as the application does it.
stack() {
  local tag="$1" base="$2" number=0 pair id dir config layers=() diffs='[]' picked='[]'
  shift 2
  mkdir -p "$work/stack/base" "$work/stack/out"
  docker save "$base" | tar -x -C "$work/stack/base"
  local layer
  while IFS= read -r layer; do
    number=$((number + 1)); mv "$work/stack/base/$layer" "$work/stack/out/$number.tar"; layers+=("$number.tar")
  done < <(jqr '.[0].Layers[]' < "$work/stack/base/manifest.json")
  config="$work/stack/base/$(jqr '.[0].Config' < "$work/stack/base/manifest.json")"

  for pair in "$@"; do
    id="${pair%%=*}"; dir="$work/stack/$id"
    mkdir "$dir"
    docker save "${pair#*=}" | tar -x -C "$dir"
    number=$((number + 1)); layers+=("$number.tar")
    diffs="$(jq -c --argjson all "$diffs" '$all + .rootfs.diff_ids' < "$dir/$(jqr '.[0].Config' < "$dir/manifest.json")")"
    mv "$dir/$(jqr '.[0].Layers[0]' < "$dir/manifest.json")" "$work/stack/out/$number.tar"
    picked="$(jq -c --arg id "$id" --argjson all "$picked" '$all + [.tools[] | select(.id == $id) | {path, environment}]' \
      < "$tools_json")"
  done

  # The paths go in as JSON: Git Bash rewrites an argument that begins with "/".
  jq -c --argjson diffs "$diffs" --argjson picked "$picked" '
    del(.history) | .rootfs.diff_ids += $diffs
    | .config.Env |= (map(if startswith("PATH=") then "PATH=" + ([$picked[].path[], ltrimstr("PATH=")] | join(":")) else . end)
                      + [$picked[].environment | to_entries[] | "\(.key)=\(.value)"])' < "$config" > "$work/stack/out/config.json"
  jq -nc --arg tag "$tag" '[{Config: "config.json", RepoTags: [$tag], Layers: $ARGS.positional}]' \
    --args "${layers[@]}" > "$work/stack/out/manifest.json"
  tar -C "$work/stack/out" -c . | docker load > /dev/null
  rm -rf "$work/stack"
}

# in_stack <network> <image> <command>: as a check runs, user 1001 with no rights to gain.
in_stack() {
  docker run --rm -i --name "spire-tools-test-run-$$" --network "$1" --user 1001:1001 --cap-drop ALL \
    --security-opt no-new-privileges --cpus 4 "$2" sh -c "$3"
}

run_stacked() {
  local mode="$1" base="$2" tag="spire-tools-test-stacked:$$" last status=0
  shift 2
  last="${*: -1}"; last="${last%%=*}"
  stack "$tag" "$base" "$@"
  if [ "$mode" = wrapper ]; then
    tar -C "$here/wrapper-test" -c . \
      | in_stack bridge "$tag" 'mkdir "$HOME/project" && cd "$HOME/project" && tar -x && ./mvnw -version' || status=$?
  else
    in_stack none "$tag" "$(field "$last" .smoke)" < /dev/null || status=$?
  fi
  docker rmi "$tag" > /dev/null
  [ "$status" -eq 0 ] || fail "$last does not run on the base ($mode, exit code $status)"
  echo "check-block: $last runs on the base as user 1001 ($mode)"
}

# Every layer is written by GNU tar in one container, as root: a Windows host cannot make an owner or a device.
# A case is one change to the same good tree, so it can break one rule only.
self_test_layers='
set -eu
folder=opt/spire/tools/demo/1.0
layer() { # layer <case> [tar option...]: the tree of this case as a docker save
  name=$1; shift
  mkdir -p "/out/$name"
  tar -C /tree "$@" -cf "/out/$name/layer.tar" opt $extra
  echo "[{\"Config\":\"config.json\",\"Layers\":[\"layer.tar\"]}]" > "/out/$name/manifest.json"
}
fresh() {
  rm -rf /tree; extra=
  mkdir -p "/tree/$folder/bin" "/tree/$folder/lib/deep"
  echo licence > "/tree/$folder/LICENSE"; echo tool > "/tree/$folder/bin/tool"; echo data > "/tree/$folder/lib/deep/a -> b"
  chmod 755 "/tree/$folder/bin/tool"
  ln -s ../../bin/tool "/tree/$folder/lib/deep/tool"; ln -s "/$folder/bin" "/tree/$folder/absolute"
  ln "/tree/$folder/bin/tool" "/tree/$folder/bin/same"
}
umask 022
fresh; layer good
fresh; layer layers; echo "[{\"Config\":\"config.json\",\"Layers\":[\"layer.tar\",\"layer.tar\"]}]" > /out/layers/manifest.json
fresh; mkdir /tree/etc; echo x > /tree/etc/passwd; extra=etc/passwd; layer outside
fresh; mkdir /tree/opt/spire/tools/demo/2.0; layer outside-version
fresh; mkdir /tree/opt/spire/cache; layer outside-spire
fresh; echo x > "/tree/$folder/up"; layer outside-climb --transform "flags=r;s|/up\$|/../../up|"
fresh; layer outside-hardlink --transform "flags=h;s|.*|etc/shadow|"
fresh; chmod 777 /tree/opt/spire; layer parent-mode
fresh; chown 1001 /tree/opt/spire/tools; layer parent-owner
fresh; ln -s /etc /tree/link; extra=link; layer parent-link --transform "flags=r;s|^link$|opt/spire|"
fresh; touch "/tree/$folder/lib/.wh.libc.so"; layer whiteout
fresh; touch "/tree/$folder/lib/.wh..wh..opq"; layer whiteout-folder
fresh; mknod "/tree/$folder/null" c 1 3; layer device
fresh; mkfifo "/tree/$folder/pipe"; layer device-pipe
fresh; chmod 4755 "/tree/$folder/LICENSE"; layer setuid
fresh; chmod 2755 "/tree/$folder/LICENSE"; layer setgid
fresh; chown 1001:1001 "/tree/$folder/LICENSE"; layer owner
fresh; chmod 600 "/tree/$folder/LICENSE"; layer unreadable
fresh; chmod 744 "/tree/$folder/LICENSE"; layer unreadable-run
fresh; chmod 754 "/tree/$folder/lib"; layer unreadable-folder
fresh; chmod 646 "/tree/$folder/LICENSE"; layer writable
fresh; ln -s /etc/passwd "/tree/$folder/away"; layer link
fresh; ln -s ../../../../../etc/passwd "/tree/$folder/away"; layer link-climb
fresh; ln -s ../../demo/2.0 "/tree/$folder/lib/away"; layer link-version
fresh; ln -s absolute/../../x "/tree/$folder/away"; layer link-through-link
fresh; rm "/tree/$folder/LICENSE"; layer licence
tar -C /out -c .
'

self_test() {
  local dir name rule rules cases=0
  mkdir "$work/cases"
  docker run --rm -i --name "spire-tools-test-self-$$" --network none "$self_test_image" bash -s \
    <<< "$self_test_layers" | tar -x -C "$work/cases"
  for dir in "$work/cases"/*/; do
    name="$(basename "$dir")"; rule="${name%%-*}"; cases=$((cases + 1))
    if check_saved "$dir" demo 1.0 LICENSE > "$work/found"; then
      [ "$name" = good ] || fail "self-test $name: the bad layer passed"
      echo "  $name: passes"
      continue
    fi
    [ "$name" != good ] || { cat "$work/found" >&2; fail "self-test good: the good layer was refused"; }
    rules="$(sed 's/:.*//' "$work/found" | sort -u | tr '\n' ' ')"
    [ "$rules" = "$rule " ] || { cat "$work/found" >&2; fail "self-test $name: refused for '$rules', expected '$rule'"; }
    echo "  $name: refused, $(head -1 "$work/found")"
  done
  # An empty list of cases would pass the loop.
  for rule in good layers outside parent whiteout device setuid setgid owner unreadable writable link licence; do
    compgen -G "$work/cases/$rule*" > /dev/null || fail "self-test: no case for '$rule'"
  done
  echo "check-block.sh self-test: $cases cases passed"
}

case "${1:-}" in
  --self-test) [ $# -eq 1 ] || fail "usage: check-block.sh --self-test"; self_test ;;
  --stacked | --wrapper)
    [ $# -ge 3 ] || fail "usage: check-block.sh $1 <base> <id>=<image>..."
    mode="${1#--}"; shift; run_stacked "$mode" "$@" ;;
  '' | -*) fail "usage: check-block.sh <id> <image> | --stacked | --wrapper | --self-test" ;;
  *) [ $# -eq 2 ] || fail "usage: check-block.sh <id> <image>"; check_image "$1" "$2" ;;
esac
