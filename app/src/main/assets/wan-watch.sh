#!/system/bin/sh
# Detect the interface selected by Android policy routing and persist it into
# Honk's SQLite-backed active configuration. Never use wan_interface: auto.
HOME_DIR=/data/adb/honk-only
RUN="$HOME_DIR/run"
CONFIG="$HOME_DIR/config.dae"
BOXCTL="$HOME_DIR/bin/boxctl"
CORE="$HOME_DIR/bin/honk"
LOG="$RUN/wan-watch.log"
STOP="$RUN/wan-watch.stop"
PIDFILE="$RUN/wan-watch.pid"
API=http://127.0.0.1:9527/api/v1
umask 077
mkdir -p "$RUN"
exec >>"$LOG" 2>&1

if [ -f "$PIDFILE" ]; then
  old=$(cat "$PIDFILE" 2>/dev/null)
  case "$old" in *[!0-9]*|'') old="";; esac
  if [ -n "$old" ] && kill -0 "$old" 2>/dev/null; then
    echo "watcher already active pid=$old"
    exit 0
  fi
fi
printf '%s\n' "$$" > "$PIDFILE"
cleanup() { rm -f "$PIDFILE"; }
trap cleanup EXIT
trap 'cleanup; exit 0' HUP INT TERM
echo "[$(date)] watcher started"

iface_from_route() {
  for target in 223.5.5.5 8.8.8.8; do
    out=$(ip -4 route get "$target" 2>/dev/null)
    dev=$(printf '%s\n' "$out" | sed -n 's/.*[[:space:]]dev[[:space:]]\([^[:space:]]*\).*/\1/p' | head -n 1)
    case "$dev" in tun*|ppp*|wg*|vpn*) continue;; esac
    if [ -n "$dev" ]; then printf '%s\n' "$dev"; return 0; fi
  done
  out=$(ip -6 route get 2001:4860:4860::8888 2>/dev/null)
  dev=$(printf '%s\n' "$out" | sed -n 's/.*[[:space:]]dev[[:space:]]\([^[:space:]]*\).*/\1/p' | head -n 1)
  case "$dev" in tun*|ppp*|wg*|vpn*) return 1;; esac
  [ -n "$dev" ] && printf '%s\n' "$dev"
}

api_request() {
  method=$1
  url=$2
  data=${3:-}
  output=$4
  secret=$(awk '
    /^[[:space:]]*native_api[[:space:]]*\{/ { in_api=1; next }
    in_api && /^[[:space:]]*secret[[:space:]]*:/ {
      sub(/^[^:]*:[[:space:]]*/, "")
      gsub(/^[\047"]|[\047"][[:space:]]*$/, "")
      print
      exit
    }
    in_api && /^[[:space:]]*\}/ { in_api=0 }
  ' "$CONFIG")
  [ -n "$secret" ] || { echo "Native API secret missing in config.dae"; return 1; }
  if command -v curl >/dev/null 2>&1; then
    if [ "$method" = GET ]; then
      curl -fsS --max-time 10 -H "Authorization: Bearer $secret" "$url" -o "$output"
    else
      curl -fsS --max-time 10 -X "$method" -H "Authorization: Bearer $secret" -H 'Content-Type: application/json' -H "Idempotency-Key: wan-interface-$(date +%s)-$$" -d "$data" "$url" -o "$output"
    fi
  elif command -v wget >/dev/null 2>&1; then
    if [ "$method" = GET ]; then
      wget -q -T 10 -O "$output" --header="Authorization: Bearer $secret" "$url"
    else
      wget -q -T 10 -O "$output" --header="Authorization: Bearer $secret" --header='Content-Type: application/json' --header="Idempotency-Key: wan-interface-$(date +%s)-$$" --post-data="$data" "$url"
    fi
  else
    echo "curl/wget unavailable; refusing unsafe WAN change"
    return 1
  fi
}

replace_wan() {
  new_iface=$1
  case "$new_iface" in *[!A-Za-z0-9_.:-]*|'') echo "invalid interface name: $new_iface"; return 1;; esac
  export_file="$RUN/config.active.export"
  candidate="$RUN/config.wan.new"
  response="$RUN/api.response"
  # This endpoint returns plain text; it does not accept kind=archive.
  api_request GET "$API/x-honk/config/export" "" "$export_file" || return 1
  grep -q 'global[[:space:]]*{' "$export_file" || { echo "active config export is not a DAE config"; return 1; }
  # Export intentionally omits listener secrets. Restore the app-managed bearer
  # secret into the native_api block before importing the updated active tree.
  secret=$(awk '
    /^[[:space:]]*native_api[[:space:]]*\{/ { in_api=1; next }
    in_api && /^[[:space:]]*secret[[:space:]]*:/ {
      sub(/^[^:]*:[[:space:]]*/, "")
      gsub(/^[\047"]|[\047"][[:space:]]*$/, "")
      print
      exit
    }
    in_api && /^[[:space:]]*\}/ { in_api=0 }
  ' "$CONFIG")
  [ -n "$secret" ] || { echo "cannot preserve Native API secret"; return 1; }
  awk -v iface="$new_iface" -v secret="$secret" '
    BEGIN { in_global=0; done=0; in_api=0; secret_done=0 }
    /^[[:space:]]*global[[:space:]]*\{/ { in_global=1 }
    in_global && /^[[:space:]]*wan_interface[[:space:]]*:/ {
      indent=$0; sub(/wan_interface.*/, "", indent)
      print indent "wan_interface: " iface
      done=1; next
    }
    /^[[:space:]]*native_api[[:space:]]*\{/ { in_api=1; print; next }
    in_api && /^[[:space:]]*secret[[:space:]]*:/ {
      indent=$0; sub(/secret.*/, "", indent)
      print indent "secret: \"" secret "\""
      secret_done=1; next
    }
    in_api && /^[[:space:]]*\}/ {
      if (!secret_done) print "        secret: \"" secret "\""
      in_api=0
    }
    { print }
    in_global && /^[[:space:]]*}/ { in_global=0 }
    END { if (!done || !secret_done && !in_api) exit 3 }
  ' "$export_file" > "$candidate" || { echo "wan_interface missing or native_api block invalid"; return 1; }
  cp "$CONFIG" "$CONFIG.wan.bak" 2>/dev/null || return 1
  cp "$candidate" "$CONFIG.new" && chmod 0600 "$CONFIG.new" && mv -f "$CONFIG.new" "$CONFIG" || return 1
  api_request POST "$API/x-honk/config/import" '{"replace":true}' "$response" || {
    cp "$CONFIG.wan.bak" "$CONFIG"; return 1;
  }
  op=$(sed -n 's/.*"operation_id"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$response")
  [ -n "$op" ] || { cp "$CONFIG.wan.bak" "$CONFIG"; echo "import did not return operation_id"; return 1; }
  n=0
  while [ "$n" -lt 60 ]; do
    api_request GET "$API/operations/$op" "" "$response" || { n=$((n+1)); sleep 1; continue; }
    grep -q '"status"[[:space:]]*:[[:space:]]*"succeeded"' "$response" && return 0
    grep -q '"status"[[:space:]]*:[[:space:]]*"failed"' "$response" && break
    n=$((n+1)); sleep 1
  done
  cp "$CONFIG.wan.bak" "$CONFIG"
  echo "config import failed or timed out"
  return 1
}

last=$(grep -E '^[[:space:]]*wan_interface[[:space:]]*:' "$CONFIG" | head -n 1 | sed -E "s/^[^:]*:[[:space:]]*['\"]?([^'\"]*).*/\1/")
echo "initial configured WAN=$last"
candidate=""
count=0
while [ ! -f "$STOP" ]; do
  now=$(iface_from_route)
  if [ -z "$now" ] || [ "$now" = "$last" ]; then
    candidate=""
    count=0
  elif [ "$now" = "$candidate" ]; then
    count=$((count+1))
  else
    candidate=$now
    count=1
  fi
  # First observation plus three 10-second intervals = at least 30 seconds stable.
  if [ -n "$candidate" ] && [ "$count" -ge 4 ]; then
    echo "route stable for 30s: $last -> $candidate"
    if replace_wan "$candidate"; then
      echo "active SQLite config updated; restarting Honk through boxctl"
      "$BOXCTL" --home "$HOME_DIR" --core honk --bin-path "$CORE" --config "$CONFIG" down || {
        echo "boxctl down failed; refusing automatic restart"; exit 1;
      }
      if [ -f "$RUN/wifi-control-enabled" ]; then
        "$BOXCTL" --home "$HOME_DIR" --core honk --bin-path "$CORE" --config "$CONFIG" up ebpf &&
          "$BOXCTL" --home "$HOME_DIR" --core honk --bin-path "$CORE" --config "$CONFIG" monitor
      else
        "$BOXCTL" --home "$HOME_DIR" --core honk --bin-path "$CORE" --config "$CONFIG" boot
      fi
      rc=$?
      if [ "$rc" -eq 0 ]; then
        last=$candidate
      else
        echo "Honk restart failed after WAN update (exit=$rc)"
      fi
    else
      echo "WAN update failed; keeping current active config"
    fi
    candidate=""
    count=0
  fi
  sleep 10
done
echo "[$(date)] watcher stopped"
