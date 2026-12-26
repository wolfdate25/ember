#!/system/bin/sh
# OppoPilot managed lhdc-v1
# Ember: LHDC v3 allowlist for ColorOS Bluetooth (OPD2515 / OPD2516, ColorOS 17).
# Adapted from the local "LHDC Allowlist (ColorOS)" KernelSU module.
#
# Rebuilds ColorOS's Bluetooth interop list from the current stock file, adds the chosen address
# prefixes to the [OplusA2dpEnableLhdcV3Codec] section, and bind-mounts the result over the stock
# file. Live bind mounts are staged under /data/format_unclear/bt_interop so /data/adb and
# oppopilot never appear in app mountinfo. Boot invocations are guarded by a model/firmware check
# and a boot-pending tripwire cleared by service.d once sys.boot_completed=1.
#
# LHDC_SRC / LHDC_DIR / LHDC_STAGE / LHDC_MOUNTS / LHDC_POST_FS / LHDC_SERVICE / LHDC_DRY exist
# for JVM-side tests only.
set -eu

SRC=${LHDC_SRC:-/system/etc/bluetooth/bt_interop_iot_list.conf}
D=${LHDC_DIR:-/data/adb/oppopilot/lhdc}
STAGE=${LHDC_STAGE:-/data/format_unclear/bt_interop}
MOUNTS=${LHDC_MOUNTS:-/proc/mounts}
POST_FS=${LHDC_POST_FS:-/data/adb/post-fs-data.d/oppopilot-lhdc.sh}
SERVICE=${LHDC_SERVICE:-/data/adb/service.d/oppopilot-lhdc.sh}
OUT=$D/bt_interop_iot_list.conf
BOOT_PENDING=$D/boot-pending
SECTION='[OplusA2dpEnableLhdcV3Codec]'

status() { printf '%s\n' "$1" > "$D/status" 2>/dev/null || true; }
mounted() { grep -q " $SRC " "$MOUNTS" 2>/dev/null; }
is_ember_hook() { [ -f "$1" ] && head -n 3 "$1" | grep -qF '# OppoPilot managed lhdc-v1'; }

[ -d "$D" ] && [ ! -L "$D" ] || exit 0

# Detect boot-time execution (either explicit `boot` arg or invoked from post-fs-data.d).
is_boot=0
case "${1:-}" in
  boot) is_boot=1 ;;
  '')
    case "$0" in
      */post-fs-data.d/*) is_boot=1 ;;
    esac
    ;;
esac

# Same firmware table as core/Firmware.java: ColorOS 17 on Android 17 (OPD2515 / OPD2516) only.
if [ -z "${LHDC_DRY:-}" ]; then
  case "$(getprop ro.product.model)" in
    OPD2515|OPD2516) ;;
    *) status 'error: unsupported model'; exit 0 ;;
  esac
  case "$(getprop ro.build.version.sdk):$(getprop ro.build.version.oplusrom)" in
    37:V17|37:V17.*|37:17|37:17.*) ;;
    *) status 'error: unsupported firmware'; exit 0 ;;
  esac
fi

if [ "$is_boot" = 1 ]; then
  if [ -f "$BOOT_PENDING" ]; then
    if is_ember_hook "$POST_FS"; then rm -f "$POST_FS"; fi
    if is_ember_hook "$SERVICE"; then rm -f "$SERVICE"; fi
    rm -f "$BOOT_PENDING"
    status 'error: previous cold boot did not complete; auto-apply disabled for safety'
    echo 'skipped-bootloop-guard'
    exit 0
  fi
  date +%s > "$BOOT_PENDING" 2>/dev/null || touch "$BOOT_PENDING"
else
  rm -f "$BOOT_PENDING"
fi

# Soft reboots keep mounts: drop an earlier bind so the stock file is read.
if [ -z "${LHDC_DRY:-}" ]; then
  n=0
  while mounted && [ "$n" -lt 4 ]; do umount "$SRC" 2>/dev/null || break; n=$((n + 1)); done
  if mounted; then status 'error: could not remove the earlier bind'; exit 1; fi
fi

cleanup_stage() {
  if [ -z "${LHDC_DRY:-}" ] && [ ! -L "$STAGE" ]; then rm -rf "$STAGE"; fi
}

if [ ! -f "$D/prefixes" ]; then
  cleanup_stage
  rm -f "$BOOT_PENDING"
  status off
  exit 0
fi
if [ ! -f "$SRC" ]; then
  rm -f "$BOOT_PENDING"
  status 'error: stock interop list missing'
  exit 0
fi

# Only well-formed lowercase 3-byte prefixes; anything else is ignored.
PREFIXES=$(grep -E '^[0-9a-f]{2}:[0-9a-f]{2}:[0-9a-f]{2}$' "$D/prefixes" | sort -u | paste -sd, - || true)
if [ -z "$PREFIXES" ]; then
  cleanup_stage
  rm -f "$BOOT_PENDING"
  status off
  exit 0
fi

awk -v sec="$SECTION" -v add="$PREFIXES" '
  function addline() { print "AddressBlacklist=" add; done = 1 }
  { sub(/\r$/, "") }
  /^\[/ {
    if (insec && !done) addline()
    insec = ($0 == sec)
    if (insec) found = 1
  }
  insec && !done && /^AddressBlacklist=/ {
    if ($0 == "AddressBlacklist=") print $0 add; else print $0 "," add
    done = 1
    next
  }
  { print }
  END {
    if (insec && !done) addline()
    if (!found) printf "\n%s\nAddressBlacklist=%s\n", sec, add
  }' "$SRC" > "$OUT.new" || { status 'error: could not build the list'; exit 1; }

grep -qxF "$SECTION" "$OUT.new" || { rm -f "$OUT.new"; status 'error: built list incomplete'; exit 1; }
chmod 644 "$OUT.new"
if [ -z "${LHDC_DRY:-}" ]; then
  chown root:root "$OUT.new"
  chcon u:object_r:system_file:s0 "$OUT.new"
fi
mv -f "$OUT.new" "$OUT"

if [ -z "${LHDC_DRY:-}" ]; then
  bind_src="$OUT"
  stage_parent=$(dirname "$STAGE")
  if [ -d "$stage_parent" ] && [ ! -L "$stage_parent" ] && [ ! -L "$STAGE" ]; then
    rm -rf "$STAGE"
    mkdir -p "$STAGE"
    chmod 755 "$STAGE"
    chown root:root "$STAGE"
    chcon u:object_r:system_file:s0 "$STAGE" 2>/dev/null || true
    cp -f "$OUT" "$STAGE/bt_interop_iot_list.conf" || { status 'error: stage copy failed'; exit 1; }
    chmod 644 "$STAGE/bt_interop_iot_list.conf"
    chown root:root "$STAGE/bt_interop_iot_list.conf"
    chcon u:object_r:system_file:s0 "$STAGE/bt_interop_iot_list.conf"
    bind_src="$STAGE/bt_interop_iot_list.conf"
  fi
  mount --bind "$bind_src" "$SRC" || { status 'error: bind mount failed'; exit 1; }
  cmp -s "$OUT" "$SRC" || { umount "$SRC" 2>/dev/null || true; status 'error: readback differs'; exit 1; }
fi
status "active $PREFIXES"
