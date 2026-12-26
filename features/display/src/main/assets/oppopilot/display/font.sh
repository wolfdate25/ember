#!/system/bin/sh
# Ember: system font bind-mount manager for ColorOS 17 (OPD2515 / OPD2516).
#
# Mounts the user-chosen font file and Ember's patched font XMLs over /system and /system_ext
# without touching any read-only partition. Live bind-mount sources are mirrored under
# /data/format_unclear/font/.sys_stage so /data/adb and oppopilot never appear in mountinfo.
# - Temporary root: cold reboots always return to stock fonts (use Re-apply saved font after re-root).
# - Permanent root: optional cold-boot auto-apply (boot-enable) installs a post-fs-data.d hook
#   guarded by a boot-pending tripwire cleared by service.d once sys.boot_completed=1.
#
# Usage: font.sh apply | boot | boot-enable | boot-disable | restore | status
# FONT_DIR / FONT_STAGE / FONT_MOUNTS / FONT_POST_FS / FONT_SERVICE / FONT_DRY exist for JVM tests.
set -eu

D=${FONT_DIR:-/data/adb/oppopilot/fonts}
STAGE=${FONT_STAGE:-/data/format_unclear/font/.sys_stage}
MOUNTS=${FONT_MOUNTS:-/proc/1/mounts}
LIST=$D/mounts.list
STATUS=$D/status
BOOT_FLAG=$D/boot-enabled
BOOT_PENDING=$D/boot-pending
POST_FS=${FONT_POST_FS:-/data/adb/post-fs-data.d/oppopilot_fonts.sh}
SERVICE=${FONT_SERVICE:-/data/adb/service.d/oppopilot_fonts.sh}

# Android apps (including Ember's su shell) run in an isolated per-app mount namespace.
# Re-enter PID 1's global mount namespace so bind mounts are inherited by zygote on soft reboot.
if [ -z "${FONT_DRY:-}" ] && [ -z "${FONT_IN_GLOBAL_NS:-}" ]; then
  self_ns=$(readlink /proc/self/ns/mnt 2>/dev/null || true)
  init_ns=$(readlink /proc/1/ns/mnt 2>/dev/null || true)
  if [ -n "$self_ns" ] && [ -n "$init_ns" ] && [ "$self_ns" != "$init_ns" ]; then
    export FONT_IN_GLOBAL_NS=1
    exec /system/bin/nsenter -t 1 -m -- /system/bin/sh "$0" "$@"
  fi
fi

ALL_TARGETS="
/system/fonts/Roboto-Regular.ttf
/system/fonts/RobotoStatic-Regular.ttf
/system/fonts/SysSans-En-Regular.ttf
/system/fonts/OplusOSUI-XThin.ttf
/system/etc/font_fallback.xml
/system/etc/fonts.xml
/system_ext/etc/fonts_base.xml
/system_ext/etc/fonts_ule.xml
"

set_status() {
  mkdir -p "$D"
  printf '%s\n' "$1" > "$STATUS"
}

is_mounted() {
  grep -q " $1 " "$MOUNTS" 2>/dev/null
}

is_ember_hook() {
  [ -f "$1" ] && head -n 3 "$1" | grep -qF '# Ember: system font'
}

unmount_all() {
  for t in $ALL_TARGETS; do
    if [ -n "${FONT_DRY:-}" ]; then continue; fi
    n=0
    while is_mounted "$t" && [ "$n" -lt 4 ]; do
      umount "$t" 2>/dev/null || umount -l "$t" 2>/dev/null || break
      n=$((n + 1))
    done
    if is_mounted "$t"; then
      set_status "error: could not unmount $t"
      echo "Could not unmount $t" >&2
      exit 1
    fi
  done
}

install_boot_hook() {
  post_dir=$(dirname "$POST_FS")
  svc_dir=$(dirname "$SERVICE")
  if [ -z "${FONT_DRY:-}" ] && [ ! -d /data/adb ]; then
    echo "KernelSU /data/adb directory missing" >&2
    exit 1
  fi
  [ ! -L "$post_dir" ] && [ ! -L "$POST_FS" ] || { echo "Unsafe post-fs-data.d symlink" >&2; exit 1; }
  [ ! -L "$svc_dir" ] && [ ! -L "$SERVICE" ] || { echo "Unsafe service.d symlink" >&2; exit 1; }
  mkdir -p "$post_dir" "$svc_dir"
  chmod 755 "$post_dir" "$svc_dir" 2>/dev/null || true
  if [ ! -f "$POST_FS" ] || is_ember_hook "$POST_FS"; then
    cat > "$POST_FS.new" <<'EOF'
#!/system/bin/sh
# Ember: system font
[ -f /data/adb/oppopilot/fonts/font.sh ] && [ -f /data/adb/oppopilot/fonts/boot-enabled ] || exit 0
sh /data/adb/oppopilot/fonts/font.sh boot >/dev/null 2>&1 || true
EOF
    chmod 755 "$POST_FS.new"
    mv -f "$POST_FS.new" "$POST_FS"
  else
    echo "Refusing to overwrite non-Ember $POST_FS" >&2
    exit 1
  fi
  if [ ! -f "$SERVICE" ] || is_ember_hook "$SERVICE"; then
    cat > "$SERVICE.new" <<'EOF'
#!/system/bin/sh
# Ember: system font
P=/data/adb/oppopilot/fonts/boot-pending
[ -f "$P" ] || exit 0
i=0
while [ "$i" -lt 120 ]; do
  [ "$(getprop sys.boot_completed 2>/dev/null)" = 1 ] && break
  sleep 2
  i=$((i + 1))
done
if [ "$(getprop sys.boot_completed 2>/dev/null)" = 1 ]; then
  sleep 10
  rm -f "$P"
fi
EOF
    chmod 755 "$SERVICE.new"
    mv -f "$SERVICE.new" "$SERVICE"
  else
    echo "Refusing to overwrite non-Ember $SERVICE" >&2
    exit 1
  fi
}

remove_boot_hook() {
  if is_ember_hook "$POST_FS"; then rm -f "$POST_FS"; fi
  if is_ember_hook "$SERVICE"; then rm -f "$SERVICE"; fi
}

mount_from_list() {
  [ -d "$D" ] && [ ! -L "$D" ] || { echo "Font directory missing" >&2; exit 1; }
  [ -f "$LIST" ] || { set_status off; echo "off"; return 1; }
  unmount_all
  use_stage=0
  if [ -z "${FONT_DRY:-}" ]; then
    stage_parent=$(dirname "$STAGE")
    if [ -d "$stage_parent" ] && [ ! -L "$stage_parent" ] && [ ! -L "$STAGE" ]; then
      rm -rf "$STAGE"
      mkdir -p "$STAGE"
      chmod 755 "$STAGE"
      chown root:root "$STAGE"
      chcon u:object_r:system_file:s0 "$STAGE" 2>/dev/null || true
      use_stage=1
    fi
  fi
  count=0
  while IFS='|' read -r src dst; do
    [ -n "$src" ] && [ -n "$dst" ] || continue
    case "$dst" in
      /system/fonts/*|/system/etc/*|/system_ext/etc/*) ;;
      *) set_status "error: disallowed target $dst"; exit 1 ;;
    esac
    case "$src" in
      "$D"/*) ;;
      *) set_status "error: disallowed source $src"; exit 1 ;;
    esac
    [ -f "$src" ] || { set_status "error: missing staged file $src"; exit 1; }
    if [ -z "${FONT_DRY:-}" ] && [ ! -f "$dst" ]; then continue; fi
    chmod 644 "$src"
    if [ -z "${FONT_DRY:-}" ]; then
      bind_src="$src"
      if [ "$use_stage" = 1 ]; then
        base=$(basename "$src")
        bind_src="$STAGE/$base"
        if [ ! -f "$bind_src" ]; then
          cp -f "$src" "$bind_src" || { unmount_all; set_status "error: stage copy failed for $base"; exit 1; }
          chmod 644 "$bind_src"
          chown root:root "$bind_src"
          chcon u:object_r:system_file:s0 "$bind_src"
        fi
      else
        chown root:root "$src"
        chcon u:object_r:system_file:s0 "$src"
      fi
      mount --bind "$bind_src" "$dst" || { unmount_all; set_status "error: bind mount failed for $dst"; exit 1; }
      cmp -s "$src" "$dst" || { unmount_all; set_status "error: readback mismatch for $dst"; exit 1; }
    fi
    count=$((count + 1))
  done < "$LIST"
  [ "$count" -gt 0 ] || { set_status "error: no mounts applied"; exit 1; }
  MOUNTED_COUNT=$count
  return 0
}

cmd=${1:-status}
case "$cmd" in
  apply)
    rm -f "$BOOT_PENDING"
    # Preserve existing opt-in boot hook on upgrade from earlier versions, otherwise stay opt-in.
    if [ ! -f "$BOOT_FLAG" ] && is_ember_hook "$POST_FS"; then
      touch "$BOOT_FLAG"
    fi
    mount_from_list || exit 0
    if [ -f "$BOOT_FLAG" ]; then
      install_boot_hook
    else
      remove_boot_hook
    fi
    set_status "active $MOUNTED_COUNT"
    echo "applied $MOUNTED_COUNT"
    ;;
  boot)
    [ -f "$BOOT_FLAG" ] && [ -f "$LIST" ] || exit 0
    # Same firmware table as core/Firmware.java: ColorOS 17 on Android 17 (OPD2515 / OPD2516) only.
    if [ -z "${FONT_DRY:-}" ]; then
      case "$(getprop ro.product.model)" in
        OPD2515|OPD2516) ;;
        *) set_status "error: unsupported model"; exit 0 ;;
      esac
      case "$(getprop ro.build.version.sdk):$(getprop ro.build.version.oplusrom)" in
        37:V17|37:V17.*|37:17|37:17.*) ;;
        *) set_status "error: unsupported firmware"; exit 0 ;;
      esac
    fi
    if [ -f "$BOOT_PENDING" ]; then
      rm -f "$BOOT_FLAG"
      remove_boot_hook
      set_status "error: previous cold boot did not complete; auto-apply disabled for safety"
      echo "skipped-bootloop-guard"
      exit 0
    fi
    date +%s > "$BOOT_PENDING" 2>/dev/null || touch "$BOOT_PENDING"
    if mount_from_list; then
      set_status "active $MOUNTED_COUNT"
      echo "boot-applied $MOUNTED_COUNT"
    else
      rm -f "$BOOT_PENDING"
    fi
    ;;
  boot-enable)
    [ -f "$D/custom.ttf" ] && [ -f "$LIST" ] || { echo "No saved font found." >&2; exit 1; }
    rm -f "$BOOT_PENDING"
    touch "$BOOT_FLAG"
    install_boot_hook
    echo "boot-enabled"
    ;;
  boot-disable)
    rm -f "$BOOT_FLAG" "$BOOT_PENDING"
    remove_boot_hook
    echo "boot-disabled"
    ;;
  restore)
    unmount_all
    if [ -z "${FONT_DRY:-}" ] && [ ! -L "$STAGE" ]; then rm -rf "$STAGE"; fi
    rm -f "$BOOT_FLAG" "$BOOT_PENDING"
    remove_boot_hook
    set_status off
    echo "restored"
    ;;
  status)
    count=0
    for t in $ALL_TARGETS; do
      if is_mounted "$t"; then
        count=$((count + 1))
        echo "mount:$t"
      fi
    done
    echo "count:$count"
    ;;
  *)
    echo "Unknown command: $cmd" >&2
    exit 2
    ;;
esac
