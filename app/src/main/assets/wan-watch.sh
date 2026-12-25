#!/system/bin/sh
# Root WAN interface watcher. Uses the active config export/import API so the
# SQLite-backed config remains authoritative; never imports a stale app copy.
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
  if [ -n "$old" ] && kill -0 "$old" 2>/dev/null; then echo "watcher already active pid=$old"; exit 0; fi
fi
printf '%s\\n' "$" > "$PIDFILE"
trap 'rm -f "$PIDFILE"' EXIT HUP INT TERM
echo "[$(date)] watcher started"

iface_from_route() {
  out=$(ip -4 route get 223.5.5.5 2>/dev/null)
  dev=$(printf '%s\n' "$out" | sed -n 's/.*[[:space:]]dev[[:space:]]\([^[:space:]]*\).*/\1/p' | head -n 1)
  if [ -n "$dev" ]; then printf '%s\n' "$dev"; return; fi
  out=$(ip -4 route get 8.8.8.8 2>/dev/null)
  dev=$(printf '%s\\n' "$out" | sed -n 's/.*[[:space:]]dev[[:space:]]\\([^[:space:]]*\\).*/\\1/p' | head -n 1)
  if [ -n "$dev" ]; then printf '%s\\n' "$dev"; return; fi
  out=$(ip -6 route get 2001:4860:4860::8888 2>/dev/null)
  printf '%s\n' "$out" | sed -n 's/.*[[:space:]]dev[[:space:]]\([^[:space:]]*\).*/\1/p' | head -n 1
}

api_request() {
  method=$1; url=$2; data=${3:-}; output=$4
  secret=$(sed -n "/^[[:space:]]*secret[[:space:]]*:/ { s/.*:[[:space:]]*['\"]\?//; s/['\"[:space:]]*$//; p; }" "$CONFIG" | head -n 1)
  [ -n "$secret" ] || { echo "Native API secret missing"; return 1; }
  if command -v curl >/dev/null 2>&1; then
    if [ "$method" = GET ]; then
      curl -fsS --max-time 8 -H "Authorization: Bearer $secret" "$url" -o "$output"
    else
      curl -fsS --max-time 8 -X "$method" -H "Authorization: Bearer $secret" -H 'Content-Type: application/json' -H "Idempotency-Key: wan-interface-$(date +%s)-$$" -d "$data" "$url" -o "$output"
    fi
  elif command -v wget >/dev/null 2>&1; then
    if [ "$method" = GET ]; then
      wget -q -T 8 -O "$output" --header="Authorization: Bearer $secret" "$url"
    else
      wget -q -T 8 -O "$output" --header="Authorization: Bearer $secret" --header='Content-Type: application/json' --header="Idempotency-Key: wan-interface-$(date +%s)-$$" --post-data="$data" "$url"
    fi
  else
    echo "curl/wget unavailable; refusing unsafe file-only WAN change"
    return 1
  fi
}

replace_wan() {
  new_iface=$1
  tmp="$RUN/config.wan.new"
  export="$RUN/config.active.export"
  response="$RUN/api.response"
  # Always start from the latest SQLite-backed configuration, not config.dae.
  api_request GET "$API/x-honk/config/export?kind=archive" "" "$export" || return 1
  grep -q 'wan_interface' "$export" || { echo "active config has no wan_interface; not changing"; return 1; }
  awk -v iface="$new_iface" '
    BEGIN { in_global=0; done=0 }
    /^[[:space:]]*global[[:space:]]*\{/ { in_global=1 }
    in_global && /^[[:space:]]*wan_interface[[:space:]]*:/ {
      indent=$0; sub(/wan_interface.*/, "", indent)
      print indent "wan_interface: " iface
      done=1; next
    }
    { print }
    in_global && /^}/ { in_global=0 }
    END { if (!done) exit 3 }
  ' "$export" > "$tmp" || return 1
  cp "$CONFIG" "$CONFIG.wan.bak" 2>/dev/null || :
  cp "$tmp" "$CONFIG.new" && chmod 0600 "$CONFIG.new" && mv -f "$CONFIG.new" "$CONFIG" || return 1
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

current=$(iface_from_route)
[ -n "$current" ] || { echo "no routed interface found; watcher idle"; exit 0; }
candidate=""
count=0
last=$(grep -E '^[[:space:]]*wan_interface[[:space:]]*:' "$CONFIG" | head -n 1 | sed -E "s/^[^:]*:[[:space:]]*['\"]?([^'\"]*).*/\1/")
echo "initial route=$current configured=$last"
while [ ! -f "$STOP" ]; do
  now=$(iface_from_route)
  if [ -z "$now" ] || [ "$now" = "$last" ]; then
    candidate=""; count=0
  elif [ "$now" = "$candidate" ]; then
    count=$((count+1))
  else
    candidate=$now; count=1
  fi
  if [ -n "$candidate" ] && [ "$count" -ge 3 ]; then
    echo "route stable for 30s: $last -> $candidate"
    if replace_wan "$candidate"; then
      echo "active config updated; restarting through boxctl"
      "$BOXCTL" --home "$HOME_DIR" --core honk --bin-path "$CORE" --config "$CONFIG" down
      if [ -f "$RUN/wifi-control-enabled" ]; then
        "$BOXCTL" --home "$HOME_DIR" --core honk --bin-path "$CORE" --config "$CONFIG" up ebpf &&
          "$BOXCTL" --home "$HOME_DIR" --core honk --bin-path "$CORE" --config "$CONFIG" monitor
      else
        "$BOXCTL" --home "$HOME_DIR" --core honk --bin-path "$CORE" --config "$CONFIG" boot
      fi
      last=$candidate
    else
      echo "WAN update failed; keeping current core/config"
    fi
    candidate=""; count=0
  fi
  sleep 10
done
rm -f "$PIDFILE"
echo "[$(date)] watcher stopped"
