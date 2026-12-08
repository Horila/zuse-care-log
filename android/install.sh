#!/usr/bin/env bash
# Zuse app: install or update on a phone over Wireless debugging, from h (Linux). Same flow as Hearth's install.sh.
# Only Samsung Galaxy S22 Ultra (SM-S908*, Horatio) or S24 Ultra (SM-S928*, Roseanne) phones are ever selected.
#
#   android/install.sh pair <ip:port> <code>   once per phone: Developer options > Wireless debugging > Pair device with pairing code
#   android/install.sh connect <ip:port>        when mDNS can't see the phone (for example over Tailscale)
#   android/install.sh [--phone s22|s24]        installs android/out/zuse-care-log.apk (run android/build.sh first)
set -euo pipefail

ADB=/mnt/storage/apps/android-sdk/platform-tools/adb
APK="$(cd "$(dirname "$0")" && pwd)/out/zuse-care-log.apk"
PKG=io.github.horila.twa

die() { echo "zuse install: $*" >&2; exit 1; }

case "${1:-}" in
  pair)    [[ $# -eq 3 ]] || die "usage: install.sh pair <ip:port> <code>"; exec "$ADB" pair "$2" "$3" ;;
  connect) [[ $# -eq 2 ]] || die "usage: install.sh connect <ip:port>"; exec "$ADB" connect "$2" ;;
esac

MODEL_RE='^SM-S9(08|28)'
while [[ $# -gt 0 ]]; do
  case "$1" in
    --phone) shift; case "${1:-}" in s22) MODEL_RE='^SM-S908' ;; s24) MODEL_RE='^SM-S928' ;; *) die "--phone s22|s24" ;; esac ;;
    *) die "unknown option $1" ;;
  esac
  shift
done
[[ -f $APK ]] || die "no signed APK at $APK; run android/build.sh first (signing.env must be in place)"

find_phones() {
  local serial state model
  while IFS=$'\t' read -r serial state; do
    [[ $state == device ]] || continue
    model=$("$ADB" -s "$serial" shell getprop ro.product.model 2>/dev/null </dev/null | tr -d '\r')
    [[ $model =~ $MODEL_RE ]] && echo "$serial"
  done < <("$ADB" devices | tail -n +2)
  return 0
}

mapfile -t PHONES < <(find_phones)
if [[ ${#PHONES[@]} -eq 0 ]]; then
  while read -r _ type addr; do
    [[ $type == _adb-tls-connect._tcp* ]] && "$ADB" connect "$addr" >/dev/null 2>&1 || true
  done < <("$ADB" mdns services 2>/dev/null | tail -n +2)
  mapfile -t PHONES < <(find_phones)
fi
[[ ${#PHONES[@]} -gt 0 ]] || die "no S22/S24 Ultra found. On the phone: Developer options > Wireless debugging on. First time: 'install.sh pair <ip:port> <code>'."
[[ ${#PHONES[@]} -eq 1 ]] || die "more than one phone connected: add --phone s22 or --phone s24"
S=${PHONES[0]}

echo "Installing $PKG on $("$ADB" -s "$S" shell getprop ro.product.model | tr -d '\r') ($S)"
"$ADB" -s "$S" install -r "$APK"
echo; echo "Done. Turn Wireless debugging off again when finished."
