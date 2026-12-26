#!/system/bin/sh
# OppoPilot managed gpu-v1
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
D=/data/adb/oppopilot/gpu
[ -d "$D" ] && [ ! -L "$D" ] && [ -f "$D/startup-mhz" ] || exit 0
# Boot-loop tripwire: if a previous cold boot crashed/rebooted right after applying the floor,
# skip automatic retry until the user re-enables from Ember.
PENDING=$D/boot-pending
if [ -f "$PENDING" ]; then exit 0; fi
# No foreground polling. This is an explicit, one-shot global startup choice (bounded wait).
i=0
while [ "$i" -lt 150 ]; do
 [ "$(getprop sys.boot_completed 2>/dev/null || true)" = 1 ] && break
 sleep 2
 i=$((i + 1))
done
[ "$(getprop sys.boot_completed 2>/dev/null || true)" = 1 ] || exit 0
G=/sys/class/kgsl/kgsl-3d0
F=$G/gmu/dcvs_tunables/min_freq_mhz
I=$G/ifpc
mhz=$(cat "$D/startup-mhz")
case "$mhz" in 1025|1150|1225) ;; *) exit 1;; esac
case " $(cat "$G/freq_table_mhz") " in *" $mhz "*) ;; *) exit 1;; esac
old_f=$(cat "$F"); old_i=$(cat "$I")
ok=0
trap 'if [ "$ok" = 0 ]; then echo "$old_f" > "$F" 2>/dev/null || true; echo "$old_i" > "$I" 2>/dev/null || true; rm -f "$PENDING"; fi' EXIT
date +%s > "$PENDING" 2>/dev/null || touch "$PENDING"
echo "$mhz" > "$F" && echo 0 > "$I" || exit 1
[ "$(cat "$F")" = "$mhz" ] && [ "$(cat "$I")" = 0 ] || exit 1
ok=1
sleep 10
rm -f "$PENDING"
