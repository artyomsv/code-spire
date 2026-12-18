#!/bin/sh
# One HTTP answer for WebPodIT, run by nc for each connection. It reads the request to its blank line first: a server
# that closes before that may reset its own answer away.
while read -r line; do
    [ "$(printf %s "$line" | tr -d '\r')" = "" ] && break
done
printf 'HTTP/1.0 200 OK\r\n\r\nTEST-site-answer\n'
