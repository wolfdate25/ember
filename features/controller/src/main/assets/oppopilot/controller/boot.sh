#!/system/bin/sh
# OppoPilot managed controller-v1
# SPDX-License-Identifier: GPL-3.0-only
# Same firmware table as core/Firmware.java: ColorOS 17 on Android 17 (OPD2515 / OPD2516) only.
set -eu
case "$(getprop ro.product.model)" in
 OPD2515|OPD2516) ;;
 *) exit 1 ;;
esac
case "$(getprop ro.build.version.sdk):$(getprop ro.build.version.oplusrom)" in
 37:V17|37:V17.*|37:17|37:17.*) ;;
 *) exit 1 ;;
esac
C=/data/adb/oppopilot/controller
[ -d "$C" ] && [ ! -L "$C" ] && [ -f "$C/ready" ] && [ ! -f "$C/disabled" ] || exit 0
if ! mkdir "$C/running" 2>/dev/null; then
 # A previous boot's PID/lock cannot describe a live supervisor in this boot.
 if [ -f "$C/running/boot" ] && ! cmp -s "$C/running/boot" /proc/sys/kernel/random/boot_id; then
  rm -rf "$C/running"
  mkdir "$C/running" || exit 1
 else
  # Same-boot ambiguity is fail-closed; explicit Stop/Start reviews and clears the lock.
  exit 1
 fi
fi
cat /proc/sys/kernel/random/boot_id > "$C/running/boot"
echo $$ > "$C/pid"
trap 'rm -f "$C/pid"; rm -rf "$C/running"' EXIT
crashes=0
while [ ! -f "$C/disabled" ]; do
 started=$(date +%s 2>/dev/null || echo 0)
 "$C/rumblebridged" >> "$C/log" 2>&1 || true
 [ ! -f "$C/disabled" ] || break
 ended=$(date +%s 2>/dev/null || echo 0)
 if [ "$started" -gt 0 ] && [ "$ended" -gt 0 ] && [ $((ended - started)) -lt 10 ]; then
  crashes=$((crashes + 1))
  if [ "$crashes" -ge 5 ]; then
   printf '%s %s\n' "$(date '+%F %T' 2>/dev/null || echo boot)" 'rumblebridged exited rapidly 5 times; supervisor stopped for safety' >> "$C/log"
   exit 1
  fi
 else
  crashes=0
 fi
 sleep 3
done
