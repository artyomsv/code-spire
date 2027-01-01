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
#   damaged     the layer cannot be read to its end, or one of the commands that read it failed
#   form        a header is not in the one form that layer-headers.mjs names, so two readers could read it in two ways
#   attribute   an extended attribute, such as a file capability
#   outside     an entry, or the target of a hard link, is outside /opt/spire/tools/<tool>/<version>
#   parent      a parent folder is not a folder of root with mode 755
#   name        the name has an empty part or a "."
#   twice       the same path is listed twice
#   folder      the parent of the entry is not a folder that the layer listed before it, so it can be a link
#   whiteout    the entry would delete a file of a layer below
#   device      the entry is not a file, a folder or a link
#   setuid      setgid
#   owner       the entry is not of root
#   unreadable  user 1001 cannot read or run it
#   writable    user 1001 can write to it
#   link        a symbolic link leaves the folder
#   licence     a licence file that tools.json names is not in the block, or is not a file with content
#
# Needs docker, jq, node and GNU tar.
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
FILENAME == ARGV[1] { names[FNR] = $0; count = FNR; next }
{
  name = names[FNR]
  if (!match($0, /^[^ ]+ +[0-9]+\/[0-9]+ +[0-9,]+ [0-9-]+ [0-9:]+ /)) { bad("outside", "a line that cannot be read: " $0); next }
  mode = $1; owner = $2; type = substr(mode, 1, 1)
  rest = substr($0, RLENGTH + 1)
  if (substr(rest, 1, length(name)) != name) { bad("outside", "a name that cannot be read: " $0); next }
  target = substr(rest, length(name) + 1)

  # A leading "./" is fine, and tar shows a folder with a "/" at its end.
  path = name; sub(/^\.\//, "", path); if (type == "d") sub(/\/$/, "", path)
  again = path in kind
  if (!again) kind[path] = type
  if (path in parents) {
    if (type != "d" || owner != "0/0" || mode != "drwxr-xr-x") { bad("parent", path " is " mode " " owner); next }
    if (again) { bad("twice", path); next }
    if (path != "opt") inFolder(path)
    next
  }
  if (climbs(path) || (path != folder && index(path, folder "/") != 1)) { bad("outside", path); next }
  if (path == folder && type != "d") { bad("outside", path " is not a folder"); next }
  if (path ~ /(^|\/)\.?(\/|$)/) { bad("name", path); next }
  if (again) { bad("twice", path); next }
  if (!inFolder(path)) next
  size[path] = $3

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
    original[path] = target
  }
}
# The runtime follows a link that stands where a parent folder should be, so every parent is a folder of this layer.
function inFolder(path,    above) {
  above = path; sub(/\/[^\/]*$/, "", above)
  if (above in kind && kind[above] == "d") return 1
  bad("folder", path ": " above " is not a folder that is listed before it"); return 0
}
function isFile(path) {
  if (kind[path] == "h") path = original[path]
  return kind[path] == "-" && size[path] > 0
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
  for (i = 1; i <= n; i++) if (!isFile(folder "/" wanted[i])) bad("licence", wanted[i] " is not a file with content in the block")
  exit found ? 3 : 0
}'

# damaged <what> <file with the words of the command that failed>
damaged() { echo "damaged: $1: $(head -1 "$2")"; }

# check_saved <folder with an unpacked docker save> <tool> <version> <licence files, one per line>
# Its callers test its result, and that turns "set -e" off in here. So every command says itself what its failure means.
check_saved() {
  local dir="$1" count layer error="$1/error" status=0
  count="$(jqr '.[0].Layers | length' < "$dir/manifest.json" 2> "$error")" || { damaged manifest "$error"; return 1; }
  if [ "$count" != 1 ]; then echo "layers: the image has $count layers"; return 1; fi
  layer="$(jqr '.[0].Layers[0]' < "$dir/manifest.json" 2> "$error")" || { damaged manifest "$error"; return 1; }
  layer="$dir/$layer"
  # First, because the lists of tar say what the layer holds only when it has the one form. 3: it said why not.
  node "$here/layer-headers.mjs" "$layer" 2> "$error" || status=$?
  case "$status" in 0) ;; 3) return 1 ;; *) damaged headers "$error"; return 1 ;; esac
  tar -P --quoting-style=escape -tf "$layer" > "$dir/names" 2> "$error" || { damaged names "$error"; return 1; }
  tar -P --quoting-style=escape --numeric-owner -tvf "$layer" > "$dir/lines" 2> "$error" \
    || { damaged lines "$error"; return 1; }
  awk -v tool="$2" -v version="$3" -v licences="$4" "$layer_rules" "$dir/names" "$dir/lines" 2> "$error" || status=$?
  case "$status" in 0) ;; 3) return 1 ;; *) damaged rules "$error"; return 1 ;; esac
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
    # The same project with one wrong character in the checksum of Maven: the wrapper must refuse the download.
    if [ "$status" -eq 0 ] && tar -C "$here/wrapper-test" -c . | in_stack bridge "$tag" \
      'mkdir "$HOME/project" && cd "$HOME/project" && tar -x \
        && sed -i "/^distributionSha512Sum=/s/.$/x/" .mvn/wrapper/maven-wrapper.properties && ./mvnw -version' > "$work/wrong" 2>&1; then
      docker rmi "$tag" > /dev/null
      fail "the Maven wrapper ran a Maven whose checksum is wrong"
    fi
    if [ "$status" -eq 0 ] && ! grep -q distributionSha512Sum "$work/wrong"; then
      cat "$work/wrong" >&2; docker rmi "$tag" > /dev/null
      fail "the Maven wrapper failed, and not because of the checksum"
    fi
  else
    in_stack none "$tag" "$(field "$last" .smoke)" < /dev/null || status=$?
  fi
  docker rmi "$tag" > /dev/null
  [ "$status" -eq 0 ] || fail "$last does not run on the base ($mode, exit code $status)"
  echo "check-block: $last runs on the base as user 1001 ($mode)"
}

# Every layer is written by GNU tar in one container, as root: a Windows host cannot make an owner or a device.
# A case is one change to the same good tree, so it can break one rule only. A layer has the form of a real block, which is
# ustar with no owner names. A case that says "because" must be refused with those words.
self_test_layers='
set -eu
folder=opt/spire/tools/demo/1.0
layer() { # layer <case> [tar option...]: the tree of this case as a docker save
  name=$1; shift
  mkdir -p "/out/$name"
  tar -C /tree --format=ustar --numeric-owner "$@" -cf "/out/$name/layer.tar" opt $extra
  echo "[{\"Config\":\"config.json\",\"Layers\":[\"layer.tar\"]}]" > "/out/$name/manifest.json"
}
# add <case> <name in the layer> <path below /add>: one more entry at the end of a layer.
add() { tar -C /add --format=ustar --numeric-owner --no-recursion --transform "flags=r;s|.*|$2|" -rf "/out/$1/layer.tar" "$3"; }
because() { echo "$2" > "/out/$1/because"; }
# raw <case> <words of the refusal> <perl list>: headers that GNU tar does not write, after the entries of the good layer.
raw() {
  mkdir -p "/out/$1"; cp /out/good/manifest.json "/out/$1/"; because "$1" "$2"
  { cat /headers/good; perl -e "require q(/headers/lib.pl); my \$f = q($folder); print $3, qq(\0) x 1024"; } > "/out/$1/layer.tar"
}
fresh() {
  rm -rf /tree /add; extra=; mkdir -p /add/folder; echo x > /add/file
  mkdir -p "/tree/$folder/bin" "/tree/$folder/lib/deep"
  echo licence > "/tree/$folder/LICENSE"; echo tool > "/tree/$folder/bin/tool"; echo data > "/tree/$folder/lib/deep/a -> b"
  chmod 755 "/tree/$folder/bin/tool"
  ln -s ../../bin/tool "/tree/$folder/lib/deep/tool"; ln -s "/$folder/bin" "/tree/$folder/absolute"
  ln "/tree/$folder/bin/tool" "/tree/$folder/bin/same"
}
umask 022
capability=SCHILY.xattr.security.capability
fresh; layer good
mkdir /headers
cat > /headers/lib.pl <<"PERL"
# entry(type, name, content, offset => bytes...): one header with the right checksum, and its content.
sub entry {
  my ($type, $name, $content, %change) = @_;
  my $header = pack("a100 a8 a8 a8 a12 a12 a8 a1 a100 a8 a32 a32 a8 a8 a155 x12", $name, $type eq "5" ? "0000755" : "0000644",
    "0000000", "0000000", sprintf("%011o", length $content), "00000000000", " " x 8, $type, "", "ustar\x0000", "", "",
    "0000000", "0000000", "");
  substr($header, $_, length $change{$_}) = $change{$_} for keys %change;
  substr($header, 148, 8) = sprintf("%06o\0 ", unpack("%32C*", $header));
  return $header . $content . "\0" x (-length($content) % 512);
}
# extended(key=value...): an extended header.
sub extended {
  my $data = "";
  for my $record (@_) {
    my $length = length($record) + 3;
    $length++ while length("$length $record\n") > $length;
    $data .= "$length $record\n";
  }
  return entry("x", "PaxHeaders.0/x", $data);
}
1;
PERL
layer headers --blocking-factor=1; head -c -1024 /out/headers/layer.tar > /headers/good; rm -r /out/headers
raw good-raw "" "extended(qq(path=\$f/x)), entry(0, q(x), q(x)), entry(5, qq(\$f/y/), q())"; rm /out/good-raw/because
fresh; layer good-prefix --transform "flags=r;s|^|./|"
fresh; touch "/tree/$folder/$(printf "%0150d" 0)"; layer good-long-name --format=posix --pax-option=delete=?time
fresh; layer good-gzip --gzip
fresh; ln "/tree/$folder/LICENSE" "/tree/$folder/A"; layer good-licence-hardlink --sort=name
fresh; layer attribute --format=posix --pax-option "$capability:=x"
fresh; layer attribute-libarchive --format=posix --pax-option "LIBARCHIVE.xattr.user.test:=x"
# Two readers take the long name or the path. The first two layers of a size hide a capability from a reader that takes the
# size as 0, or that keeps the size of the first extended header.
capable="extended(qq($capability=x)), entry(0, qq(\$f/capable), q())"
raw form-long-name "has the type \"L\"" "entry(q(L), q(././@LongLink), qq(etc/passwd\0)), extended(qq(path=\$f/x)), entry(0, q(x), q())"
raw form-long-link "has the type \"K\"" "entry(q(K), q(././@LongLink), qq(/etc\0)), extended(qq(linkpath=/\$f/bin)), entry(2, qq(\$f/x), q())"
raw form-size-nul "the size at byte" "entry(0, qq(\$f/x), substr(entry(0, qq(\$f/y), q(-) x 1024), 0, 512), 124, qq(\0) . q(0000001000)), $capable"
raw form-size-first "has the key \"size\"" "extended(q(size=1536)), extended(q(mtime=1)), entry(0, qq(\$f/x), q()), $capable"
raw form-size-key "has the key \"size\"" "extended(q(size=1)), entry(0, qq(\$f/x), q(x))"
raw form-size-base256 "the size at byte" "entry(0, qq(\$f/x), q(x), 124, qq(\x80) . qq(\0) x 10 . qq(\1))"
raw form-size-folder "is not a file and has a size" "entry(5, qq(\$f/x), q(x))"
raw form-space "the mode at byte" "entry(0, qq(\$f/x), q(), 100, q( 000644))"
raw form-mode "holds more than permissions" "entry(0, qq(\$f/x), q(), 100, q(0040644))"
raw form-star "in its last 12 bytes" "entry(0, qq(\$f/x), q(), 508, q(tar))"
raw form-text "the name at byte" "entry(0, qq(\$f/x\0y), q())"
raw form-type-nul "has the type \"\\u0000\"" "entry(qq(\0), qq(\$f/x), q())"
raw form-type-7 "has the type \"7\"" "entry(7, qq(\$f/x), q())"
raw form-type-sparse "has the type \"S\"" "entry(q(S), qq(\$f/x), q())"
raw form-file-slash "has the name of a folder" "entry(0, qq(\$f/x/), q())"
raw form-path-slash "has the name of a folder" "extended(qq(path=\$f/x/)), entry(0, q(x), q())"
raw form-prefix-slash "has the name of a folder" "entry(0, q(), q(x), 345, qq(\$f/tool2))"
raw form-two "follows another one" "extended(q(mtime=1)), extended(q(mtime=2)), entry(0, qq(\$f/x), q())"
raw form-twice "twice" "extended(qq(path=etc/passwd), qq(path=\$f/x)), entry(0, q(x), q())"
raw form-key "has the key \"comment\"" "extended(q(comment=x)), entry(0, qq(\$f/x), q())"
raw form-value "a wrong value for" "extended(qq(path=\$f/x\0y)), entry(0, q(x), q())"
raw form-value-empty "a wrong value for" "extended(q(path=)), entry(0, qq(\$f/x), q())"
raw form-record "a record that cannot be read" "entry(q(x), q(x), q(99 path=x)), entry(0, qq(\$f/x), q())"
raw form-last "has no entry" "extended(q(mtime=1))"
fresh; layer form-gnu --format=gnu; because form-gnu "is not plain ustar"
fresh; layer form-global --format=posix --pax-option gname=root; because form-global "has the type \"g\""
fresh; cp /out/attribute/layer.tar "/tree/$folder/lib/attribute.tar"; layer good-text
fresh; layer damaged-header; printf x | dd of=/out/damaged-header/layer.tar bs=1 seek=2570 conv=notrunc status=none
big() { fresh; head -c 3000 /dev/zero > "/tree/$folder/zz"; layer "$1" --sort=name --blocking-factor=1; }
big damaged-cut; truncate -s -3000 /out/damaged-cut/layer.tar
big damaged-end; truncate -s -1024 /out/damaged-end/layer.tar
big damaged-after; cat /out/good/layer.tar >> /out/damaged-after/layer.tar
fresh; layer layers; echo "[{\"Config\":\"config.json\",\"Layers\":[\"layer.tar\",\"layer.tar\"]}]" > /out/layers/manifest.json
fresh; mkdir /tree/etc; echo x > /tree/etc/passwd; extra=etc/passwd; layer outside
fresh; mkdir /tree/opt/spire/tools/demo/2.0; layer outside-version
fresh; mkdir /tree/opt/spire/cache; layer outside-spire
fresh; echo x > "/tree/$folder/up"; layer outside-climb --transform "flags=r;s|/up\$|/../../up|"
fresh; layer outside-hardlink --transform "flags=h;s|.*|etc/shadow|"
fresh; chmod 777 /tree/opt/spire; layer parent-mode
fresh; chown 1001 /tree/opt/spire/tools; layer parent-owner
fresh; ln -s /etc /tree/link; extra=link; layer parent-link --transform "flags=r;s|^link$|opt/spire|"
fresh; layer name; add name "$folder/lib//x" file
fresh; layer name-dot; add name-dot "$folder/lib/./x" file
fresh; layer name-last; add name-last "$folder/lib/.wh.libc.so/." file
fresh; layer twice; add twice "$folder/LICENSE" file
fresh; layer twice-folder; add twice-folder "$folder/lib" folder
fresh; layer twice-parent; add twice-parent opt/spire folder
fresh; layer twice-link; ln -s bin /add/link; add twice-link "$folder/lib" link
fresh; ln -s bin "/tree/$folder/l"; layer folder; add folder "$folder/l/x" file
fresh; layer folder-file; add folder-file "$folder/LICENSE/x" file
fresh; layer folder-missing; add folder-missing "$folder/late/x" file
fresh; layer folder-late; add folder-late "$folder/late/x" file; add folder-late "$folder/late" folder
fresh; ln -s . "/tree/$folder/l"; layer folder-review; ln -s ../../../../../etc /add/out
add folder-review "$folder/l/l/l/l/l/out" out; add folder-review "$folder/out/passwd" file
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
fresh; ln -sf bin/tool "/tree/$folder/LICENSE"; layer licence-link
fresh; rm "/tree/$folder/LICENSE"; mkdir "/tree/$folder/LICENSE"; layer licence-folder
fresh; : > "/tree/$folder/LICENSE"; layer licence-empty
fresh; : > "/tree/$folder/LICENSE"; ln "/tree/$folder/LICENSE" "/tree/$folder/A"; layer licence-hardlink-empty --sort=name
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
      [ "$rule" = good ] || fail "self-test $name: the bad layer passed"
      echo "  $name: passes"
      continue
    fi
    [ "$rule" != good ] || { cat "$work/found" >&2; fail "self-test $name: the good layer was refused"; }
    rules="$(sed 's/:.*//' "$work/found" | sort -u | tr '\n' ' ')"
    [ "$rules" = "$rule " ] || { cat "$work/found" >&2; fail "self-test $name: refused for '$rules', expected '$rule'"; }
    if [ -f "$dir/because" ] && ! grep -qF -- "$(cat "$dir/because")" "$work/found"; then
      cat "$work/found" >&2; fail "self-test $name: not refused because it $(cat "$dir/because")"
    fi
    echo "  $name: refused, $(head -1 "$work/found")"
  done
  # An empty list of cases would pass the loop.
  for rule in good layers damaged form attribute outside parent name twice folder whiteout device setuid setgid owner unreadable writable link licence; do
    compgen -G "$work/cases/$rule*" > /dev/null || fail "self-test: no case for '$rule'"
  done
  # Each command that reads the good layer does its work and then fails. Only its exit code can tell.
  for rule in 'jq length' 'jq Layers\[0\]' 'tar -tf' 'tar -tvf' 'node layer-headers' 'awk -v'; do
    cases=$((cases + 1))
    if (
      for name in jq tar node awk; do
        eval "$name() { command $name \"\$@\"; case \"$name \$*\" in ${rule%% *}*${rule#* }*) return 9 ;; esac; }"
      done
      check_saved "$work/cases/good" demo 1.0 LICENSE
    ) > "$work/found"; then fail "self-test $rule: its failure passed"; fi
    grep -q '^damaged: ' "$work/found" || { cat "$work/found" >&2; fail "self-test $rule: refused for another reason"; }
    echo "  $rule fails: refused"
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
