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
    /^[[:space:]]*native_api[[:space:]]*\\{/ { in_api=1; next }
    in_api && /^[[:space:]]*secret[[:space:]]*:/ {
      sub(/^[^:]*:[[:space:]]*/, "")
      gsub(/^[\\047"]|[\\047"][[:space:]]*$/, "")
      print
      exit
    }
    in_api && /^[[:space:]]*\\}/ { in_api=0 }
  ' "$CONFIG")
  [ -n "$secret" ] || { echo "Native API secret missing in config.dae"; return 1; }
  if command -v curl >/dev/null 2>&1; then
    if [ "$method" = GET ]; then
      code=$(curl -sS --max-time 15 -H "Authorization: Bearer $secret" "$url" -o "$output" -w '%{http_code}') || {
        echo "Native API GET transport failure: $url"; return 1;
      }
    else
      key="wan-interface-$$-$(date +%s)"
      code=$(curl -sS --max-time 30 -X "$method" -H "Authorization: Bearer $secret" \
        -H 'Content-Type: application/json' -H "Idempotency-Key: $key" \
        -d "$data" "$url" -o "$output" -w '%{http_code}') || {
        echo "Native API $method transport failure: $url"; return 1;
      }
    fi
    case "$code" in
      2??) return 0 ;;
      *) echo "Native API HTTP $code: $(cat "$output" 2>/dev/null)"; return 1 ;;
    esac
  elif command -v wget >/dev/null 2>&1; then
    if [ "$method" = GET ]; then
      wget -q -T 15 -O "$output" --header="Authorization: Bearer $secret" "$url" || {
        echo "Native API GET failed: $(cat "$output" 2>/dev/null)"; return 1;
      }
    else
      key="wan-interface-$$-$(date +%s)"
      wget -q -T 30 -O "$output" --header="Authorization: Bearer $secret" \
        --header='Content-Type: application/json' --header="Idempotency-Key: $key" \
        --post-data="$data" "$url" || {
        echo "Native API $method failed: $(cat "$output" 2>/dev/null)"; return 1;
      }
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
  verified="$RUN/config.verified.export"

  # Export the accepted DB revision, including protected listener credentials.
  api_request GET "$API/x-honk/config/export?kind=archive" "" "$export_file" || return 1
  grep -q 'global[[:space:]]*{' "$export_file" || {
    echo "active config export is not a DAE config"; return 1;
  }

  # Change only global.wan_interface in the complete exported source.
  awk -v iface="$new_iface" '
    BEGIN { in_global=0; done=0 }
    /^[[:space:]]*global[[:space:]]*\\{/ { in_global=1 }
    in_global && /^[[:space:]]*wan_interface[[:space:]]*:/ {
      indent=$0; sub(/wan_interface.*/, "", indent)
      print indent "wan_interface: " iface
      done=1; next
    }
    { print }
    in_global && /^[[:space:]]*}/ { in_global=0 }
    END { if (!done) exit 3 }
  ' "$export_file" > "$candidate" || {
    echo "global.wan_interface missing in active config"; return 1;
  }

  cp "$CONFIG" "$CONFIG.wan.bak" || return 1
  cp "$candidate" "$CONFIG.new" && chmod 0600 "$CONFIG.new" &&
    mv -f "$CONFIG.new" "$CONFIG" || {
      cp "$CONFIG.wan.bak" "$CONFIG"
      return 1
    }

  # /config/import is synchronous: success returns {closed, skipped}, NOT
  # operation_id. The import itself queues and waits for the config reload.
  if ! api_request POST "$API/x-honk/config/import" '{"replace":true}' "$response"; then
    cp "$CONFIG.wan.bak" "$CONFIG"
    return 1
  fi

  grep -q '"closed"' "$response" && grep -q '"skipped"' "$response" || {
    echo "Unexpected config/import response: $(cat "$response")"
    cp "$CONFIG.wan.bak" "$CONFIG"
    return 1
  }

  # Confirm the DB-backed accepted configuration, not just the HTTP response.
  api_request GET "$API/x-honk/config/export?kind=archive" "" "$verified" || {
    echo "Import returned success but active config verification failed; leaving candidate in place"
    return 1
  }
  actual=$(awk '
    /^[[:space:]]*global[[:space:]]*\\{/ { in_global=1; next }
    in_global && /^[[:space:]]*wan_interface[[:space:]]*:/ {
      sub(/^[^:]*:[[:space:]]*/, "")
      gsub(/[\\047"[:space:]]/, "")
      print
      exit
    }
    in_global && /^[[:space:]]*}/ { in_global=0 }
  ' "$verified")
  if [ "$actual" != "$new_iface" ]; then
    echo "WAN verification mismatch: requested=$new_iface active=$actual"
    return 1
  fi
  echo "WAN interface persisted and verified in SQLite: $actual"
  return 0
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
  # Require six 10-second observations to match upstream mobile-network debounce.
  if [ -n "$candidate" ] && [ "$count" -ge 6 ]; then
    echo "route stable across six checks: $last -> $candidate"
    if replace_wan "$candidate"; then
      # Native API import already reloads and activates the DB revision.
      # Do not stop/start boxctl here: that can reset routing and Wi-Fi control.
      last=$candidate
    else
      echo "WAN update failed; keeping current active config"
    fi
    candidate=""
    count=0
  fi
  sleep 10
done
echo "[$(date)] watcher stopped"
