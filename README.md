# Ember

**One root app for the OPPO Pad Mini (`OPD2515` China / `OPD2516` Global) on ColorOS 17 — supporting both permanent KernelSU root (`init_boot` patched) and temporary KernelSU root (Shark-en / TimerRoot late-load).**

**Version 1.5.0** · [Latest Release](https://github.com/wolfdate25/ember/releases/latest) · [Changelog](CHANGELOG.md) · [Verification](docs/VERIFICATION.md) · [Architecture](docs/ARCHITECTURE.md) · [Recovery](docs/RECOVERY.md)

> **Fork notice:** `wolfdate25/ember` is descended from [Mokomis/ember](https://github.com/Mokomis/ember) and [okpossibility-oss/ember](https://github.com/okpossibility-oss/ember). It adds Global ROM (`OPD2516`) support with automatic variant-based feature filtering, Netflix HDR10/Dolby Vision & HEVC hardware codec hooks, GMS-safe bind-mount System Font & LHDC staging, per-app low-latency stylus optimization, ColorOS 17.0.1 Circle to Search / Spotlight Quick Search, HeyTap Theme Store structural DEX hooks, ColorOS `boot_monitor` soft-reboot protection, and unified boot-script safeguards.

---

## Supported Devices & Firmware

| Variant | Model (`ro.product.model`) | Tested Build (`ro.build.display.id`) | Kernel |
| :--- | :--- | :--- | :--- |
| **China ROM** | `OPD2515` | `OPD2515_17.0.1.201(CN01)` | `6.12.69-android16-6-g5fd39602326e-ab16372235-4k` |
| **Global ROM** | `OPD2516` | `OPD2516_17.0.1.200(EX01)` | `6.12.69-android16-6-g5fd39602326e-ab16372235-4k` |

- Accepts ColorOS 17 on Android 17 (`SDK 37`) on `OPD2515` and `OPD2516` only (ColorOS 16 and other models are refused fail-closed).
- Other ColorOS 17 builds are untested: the Wi-Fi no-MLO driver patch is derived dynamically on-device from your own stock driver (`WifiDriverPatch`) and skipped untouched if its structure changes.
- **Model-aware UI & hooks:** China-only features (**Google Integrations** and **HeyTap Theme Store**) are automatically hidden from navigation, Dashboard, Setup Checklist, and Vector scope sync on Global `OPD2516`, and their Xposed hooks gate on `Firmware.Variant.CN`.

---

## What It Fixes

### All ROMs (`OPD2515` China & `OPD2516` Global)

| Area | What Ember does |
| :--- | :--- |
| **Per-app refresh rate** | Choose Adaptive, 60, 120, or 144 Hz per app via a System Framework hook (`Apps` / `Display`). |
| **Netflix HDR10 / Dolby Vision & HEVC** | Per-app identity preset inside Netflix only plus an independent opt-in `isHevcEnabled` DEX hook (`c2.qti.hevc.decoder.secure`), keeping real hardware Widevine L1 untouched (`Display`). |
| **System font** | Inspects `.ttf`/`.otf` fonts (Korean/Latin coverage & variable axes), patches copies of ColorOS font XMLs cleanly, and bind-mounts without touching `/system`. Staged under `/data/format_unclear/font/.sys_stage` so `/data/adb` never leaks into app `mountinfo`; optional cold-boot auto-apply on permanent root with boot-loop tripwire (`Display`). |
| **Low-latency stylus** | Per-app Goodix touch-IC sensitivity (`sys_touch_scene_config.xml`), 120 Hz lock, VRR VSync phase offset, and optional UAH 157 scheduler boost (`Apps` / `Stylus`). |
| **Audio (low-latency, LHDC, volume)** | Per-app ColorOS low-latency audio allowlists, LHDC v3 Bluetooth prefix allowlist (GMS-safe staging under `/data/format_unclear/bt_interop` + cold-boot tripwire), ~100-step fine media volume, and a Volume-Up key suppressor with Quick Settings tile (`Audio` / `Apps`). |
| **Wi-Fi 7 / 6 GHz & stability** | Enables 6 GHz (`BandCapability=7`) preserving unrelated INI edits, generates an on-device no-MLO driver copy from your own `qca_cld3_wcn7750.ko` (zero vendor binaries shipped), and offers an optional thermal-threshold workaround (`Wi-Fi`). |
| **GPU clock floor** | Sets supported manual Adreno minimum clocks + IFPC control with readback/rollback and optional one-shot boot helper (`GPU`). |
| **Razer Kishi V3 Pro rumble** | Runs an adapted [Rumblebridge](https://github.com/Mokomis/rumblebridge) native daemon with authenticated localhost controls (`Controller`). |
| **Developer & Updates** | Optional post-boot restoration of Wireless Debugging / Developer Options / USB Debugging (`Developer`), ColorOS OTA app toggle, and signed GitHub self-updater (`Updates`). |
| **Recovery & Diagnostics** | Read-only baseline/marker inspection, sanitized diagnostic report copy (no tokens, ESN, or accounts), one-click Vector scope sync, safe soft reboot (with `boot_monitor` reset), and confirmed full reboot on permanent root (`Recovery`). |

### China ROM Only (`OPD2515` — hidden on Global `OPD2516`)

| Area | What Ember does |
| :--- | :--- |
| **Google Integrations** | Gesture-bar Circle to Search (`LauncherDexScanner`), built-in Spotlight Quick Search (Korean Choseong, calculator, settings, web), corner-swipe assistant, Hey Google / Hans freeze exemption, power-button assistant, and Play Store `pms_restore` protection (`Google`). |
| **HeyTap Theme Store** | Pure-Java structural DEX hooks inside `com.heytap.themestore` with four independent opt-in switches (`region`, `local`, `trial`, `noupdate`), plus a `system_server` `PackageInstaller` guard for `noupdate` (`Theme Store`). |

Every fix is **off by default** and explains the problem, mechanism, and caveats right next to its controls.

---

## Requirements & Installation

1. **Device:** OPPO Pad Mini (`OPD2515` or `OPD2516`) on ColorOS 17 / Android 17.
2. **Root:** [KernelSU](https://kernelsu.org) (`v3.3.1` recommended for `ksud` UAPI alignment), via either:
   - **Permanent root** (`init_boot` patched with KernelSU LKM — `RootMode` detects `late_load: false`), or
   - **Temporary root** (Shark-en / TimerRoot late-load — `RootMode` detects `late_load: true`; soft reboot only).
3. **Xposed stack** (required for hook-based features): [Zygisk Next](https://github.com/Dr-TSNG/ZygiskNext/releases) and [Vector](https://github.com/JingMatrix/Vector/releases).
4. **Install:**
   - Download `Ember-1.5.0.apk` from [Latest Release](https://github.com/wolfdate25/ember/releases/latest) and install it.
   - Grant superuser access to **Ember** in **KernelSU → Superuser**.
   - Open Ember, complete the **Setup Checklist** (or tap **Recovery → Sync Vector scopes…**), then **Soft reboot**.

### Signing & Switching Forks

Release APKs from this fork are signed with certificate (SHA-256):
```text
AF:39:8B:D3:63:C0:FF:C3:F4:81:E4:33:B7:EA:BC:59:C8:B1:E2:14:E3:B9:CD:49:E7:CA:C3:87:74:81:CA:A7
```
Verify before installing:
```sh
apksigner verify --print-certs Ember-1.5.0.apk
```
Because this fork uses its own signing key, uninstall upstream Ember APKs before switching (root grant, Vector scope, and UI history reset; `/data/adb/oppopilot` helpers and system properties are preserved). Future updates within `wolfdate25/ember` install in place (including via Ember's built-in **Updates** tab).

---

## Safety & Design Principles

- **Read-only until confirmed:** Opening screens never mutates device state. Every write names what it changes and asks first.
- **Atomic writes & readback (`core/PropStore`, `core/BootHook`):** System property writes verify readback and automatically roll back on mismatch; boot hooks fail closed if a path is symlinked or modified outside Ember.
- **Unified boot-script safeguards:** All 5 boot helpers (`font.sh`, `lhdc.sh`, `gpu/boot.sh`, `controller/boot.sh`, `wifi/boot.sh`) enforce `set -eu`, model/ColorOS 17 gates, bounded boot waits, and boot-loop tripwires / rapid-crash circuit breakers.
- **GMS `mountinfo` hygiene:** Live bind-mount sources for System Font and LHDC are mirrored under `/data/format_unclear/` so `/data/adb` and `oppopilot` paths never leak into app `mountinfo` (verified `0` leaks in `com.google.android.gms.unstable` and `com.android.vending`).
- **Dual-root safe rebooting:** Temporary root only ever offers **Soft reboot** (never a full kernel reboot, which would drop late-loaded root) and resets ColorOS's `boot_monitor_service` / `BootProtector` counters so repeated soft reboots cannot trigger `pms_restore`. Confirmed permanent root additionally offers an explicit **Full reboot…** option in Recovery.
- **No vendor blobs, no tracking:** Zero analytics, ads, or remote services (only GitHub Releases when checking for Ember updates, and localhost UDP for Rumblebridge).

> **Note:** Boot helpers under `/data/adb/oppopilot`, `/data/adb/service.d`, and `/data/adb/post-fs-data.d` run independently of the UI. Use each feature's **Restore / Remove** control before uninstalling the APK. See [docs/RECOVERY.md](docs/RECOVERY.md) for manual cleanup instructions.

---

## Build & Verification

Requires **JDK 17**, **Android SDK Platform 36**, and **NDK 27.0.12077973** (or `EMBER_RUMBLEBRIDGED_PREBUILT` pointing to a prebuilt `rumblebridged` binary).

```sh
./gradlew assembleDebug lintDebug
./tests/run-jvm-tests.sh          # 19 JVM test suites (passes on both Linux and Windows MSYS2)
python3 tests/test_wifi_recovery.py  # 13 Wi-Fi driver recovery tests
```

For signed release builds, provide keystore settings in untracked `local.properties` (`ember.sign.store`, `ember.sign.alias`, `ember.sign.pass` or `ember.sign.passFile`) or matching `EMBER_SIGN_*` environment variables.

---

## Provenance & License

- **License:** GPL-3.0-only for the manager ([LICENSE](LICENSE)); the adapted Rumblebridge native daemon retains its MIT notice. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
- **Upstream & replaced tools:** Descended from [Mokomis/ember](https://github.com/Mokomis/ember) and [okpossibility-oss/ember](https://github.com/okpossibility-oss/ember), consolidating `opd2515-refresh-manager`, `opd2515-low-latency-audio`, `WiFi-7-Toggle`, `adreno-clock-floor`, and `opd2515-wifi-fix`.
