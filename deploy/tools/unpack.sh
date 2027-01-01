#!/bin/sh
# Unpacks one vendor archive into the folder of one tool version. Runs in the first stage of every block recipe.
#
#   unpack.sh <archive> <folder>
#
# An archive with one top folder gives the content of that folder; any other archive is taken as it is.
set -eu
archive="$1"
folder="$2"
mkdir -p /unpacked "$(dirname "$folder")"

# The file name does not say the format: the recipe downloads every archive under one name.
if [ "$(head -c 2 "$archive")" = PK ]; then
  unzip -q "$archive" -d /unpacked
else
  tar -xzf "$archive" -C /unpacked
fi

set -- /unpacked/*
if [ $# -eq 1 ] && [ -d "$1" ]; then mv "$1" "$folder"; else mv /unpacked "$folder"; fi

# Checks run as user 1001: it can read and run everything, and it can change nothing.
chown -R 0:0 "$folder"
chmod -R a+rX,go-w,u-s,g-s "$folder"
