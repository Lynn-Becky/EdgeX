#!/usr/bin/env bash
# Offline APK compatibility probe. Requires Android SDK dexdump, unzip and awk.
# This verifies the DEX call edge, not whether ART/LSPosed intercepts it on-device.
set -euo pipefail
apk=${1:?Usage: DEXDUMP=/path/to/dexdump check-bing-navigation.sh /path/to/Edge.apk}
dexdump=${DEXDUMP:-dexdump}
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
unzip -qq "$apk" 'classes*.dex' -d "$tmp"
for dex in "$tmp"/classes*.dex; do
    "$dexdump" -d "$dex" | awk '
      /access        :/ { access=$0 }
      /\|\[[[:xdigit:]]+\] / {
          method=$NF
          candidate=(access ~ /PUBLIC/ && access ~ /STATIC/ &&
              method ~ /:\(Lorg\/chromium\/url\/GURL;\)Lorg\/chromium\/url\/GURL;$/)
          nav=(method ~ /^org\.chromium\.chrome\.browser\.tab\.TabImpl\.[^:]+:\(Lorg\/chromium\/content_public\/browser\/LoadUrlParams;\)/)
          cn=www=prefix=0
      }
      candidate && /const-string/ {
          if ($0 ~ /"CN"/) cn=1
          if ($0 ~ /"www\.bing\.com"/) www=1
          if ($0 ~ /"cn"/) prefix=1
          if (cn && www && prefix) print "helper", method
      }
      nav && /invoke-static/ && /:\(Lorg\/chromium\/url\/GURL;\)Lorg\/chromium\/url\/GURL;/ {
          target=$0
          sub(/^.*\}, L/,"",target); sub(/;\./,".",target); sub(/ \/\/.*$/,"",target)
          # Normalize only the declaring class path, not the parameter descriptors.
          split(target, parts, ":"); gsub(/\//,".",parts[1])
          print "edge", method, parts[1] ":" parts[2]
      }
    '
done | sort -u > "$tmp/facts"
awk '
   $1=="helper" { helpers++; helper=$2 }
   $1=="edge" { from[$3,$2]=1 }
   END {
       if (helpers!=1) { print "Expected one region rewrite helper; found", helpers > "/dev/stderr"; exit 1 }
       for (key in from) {
           split(key, pair, SUBSEP)
           if (pair[1]==helper) { print pair[2], "->", helper; matches++ }
       }
       if (!matches) { print "No direct TabImpl navigation caller found" > "/dev/stderr"; exit 1 }
   }
' "$tmp/facts"
