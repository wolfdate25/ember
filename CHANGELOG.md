# Changelog

All notable changes to this fork (`wolfdate25/ember`) of Ember for the OPPO Pad Mini (`OPD2515` CN / `OPD2516` Global, ColorOS 17 / Android 17).

## 1.5.0 (2026-12-26)
- **Global ROM (`OPD2516`) support via centralized model variants (`core/Firmware`, `core/Feature`, `app/FeatureRegistry`)**:
  - Added `Firmware.Variant` (`CN` = `OPD2515`, `GLOBAL` = `OPD2516`), `Firmware.supportedModel()`, `Firmware.modelShellTest()`, and `OPD2516_17.0.1.200(EX01)` in `TESTED_BUILDS`, unified across `Shell.guard()`, `HookSupport`, `AudioRepository`, `gpu/boot.sh`, and `SetupChecklist`.
  - Added `Feature.supports(Firmware.Variant)` filtering in `FeatureRegistry` so CN-only features (`Google`, `Theme Store`) are automatically omitted from navigation, Dashboard, Setup Checklist, and Vector scope sync on Global `OPD2516` (and their Xposed entries gate on `Firmware.Variant.CN`).
- **System Font & LHDC GMS mountinfo hygiene (`font.sh`, `lhdc.sh`)**:
  - Mirrors bind-mounted font/XML sources under `/data/format_unclear/font/.sys_stage` and LHDC interop list under `/data/format_unclear/bt_interop` (both cleaned on restore/remove) so `/data/adb` and `oppopilot` paths never appear in `/proc/<pid>/mountinfo` of `com.google.android.gms.unstable` or `com.android.vending` (`leak_hits=0` verified on live `OPD2516_17.0.1.200`).
- **Safety, architecture & test refactoring (P0–P2)**:
  - **Unified boot-script hardening**: aligned all 5 boot helpers (`font.sh`, `lhdc.sh`, `gpu/boot.sh`, `controller/boot.sh`, `wifi/boot.sh`) with `set -eu`, ColorOS 17 (`OPD2515|OPD2516`) gates, bounded `boot_completed` waits, boot-loop tripwires / rapid-crash breakers, and BusyBox fallback (`wifi/boot.sh`), locked by automatic parity assertions in `FirmwareTest`.
  - **Dual-root CLI resolution & soft-reboot `dex2oat` safeguard**: centralized `Shell.resolveKsud()` / `Shell.resolveBusybox()` across `Shell.softReboot()` and `CapabilityRepository`, unified `AudioRepository.guards()` onto `Shell.guard()`, and unmounted stale Vector `/apex/com.android.art/bin/dex2oat{64,32}` bind mounts before soft reboot (and in `emulated-soft-reboot.d`) to prevent Vector 2.2 recursive `dex2oat` self-exec hangs on subsequent APK installs.
  - **Global 6 GHz native Wi-Fi recognition**: `WifiStatus`, `WifiDashboard`, `WifiFeature`, and `CapabilityRepository.inspect()` recognize Global ROMs with no `BandCapability=3` restriction in `WCNSS_qcom_cfg.ini` as `Native · 6 GHz unrestricted` instead of `Unknown` / failing `grep`.
  - **Shared core primitives**: extracted `core/PropStore` (atomic property writes with readback & automatic rollback across 7 repositories), `core/BootHook` (fail-closed SHA-256 / ownership-marker hook management & tripwire clearer across 4 repositories), and `core/DexReader` (pure-Java lazy binary-search DEX parser replacing ~1,100 lines of duplicated parser code across `NetflixHevcDex`, `ThemeDex`, and `LauncherDexScanner`).
  - **UI modularity, Xposed prerequisite clarity & cross-platform tests**: split `DisplayFeature` into focused `NetflixHdrCard` and `SystemFontCard` renderers, updated user-facing copy to be variant-neutral (`OPD2515`/`OPD2516`), added explicit Zygisk Next + Vector prerequisite descriptions and live warning callouts when hooks are unloaded (`Audio`, `Stylus`, `Display`, `Google`, `Theme Store`, Setup Checklist), added `CoreRefactorTest`, and made all 19 JVM tests pass cleanly on both Windows MSYS2 and Linux.

## 1.4.6 (2026-12-26)
- **Netflix HEVC hardware codec (`features/display`)**: added pure-Java structural DEX scanner (`NetflixHevcDex`) and opt-in hook (`NetflixHevcHook`, `persist.ember.display.netflix_hevc`, default off) that lifts Netflix's server-side `isHevcEnabled()` gate while preserving real `MediaCodecList` verification (`c2.qti.hevc.decoder.secure`) and Widevine L1 (`40625`). Works independently of HDR presets, with no reboot or data clear required, on both permanent and temporary KernelSU root.
- **Display & Dashboard UI**: added `HEVC hardware codec` status row, Vector HEVC hook log line, and one-click toggle in Display → Netflix HDR10 / Dolby Vision & HEVC card plus live Dashboard status summary.
- **Tested-build metadata**: narrowed `Firmware.TESTED_BUILDS` / `SetupChecklist` / `README` / `module.prop` to `OPD2515_17.0.1.201(CN01)` only (matching what is empirically verified on this fork).

## 1.4.5 (2026-12-25)
- **Apps UX**: promoted `KoreanMatcher` to `:core` for Hangul Choseong search (`ㄴㅍ`, etc.) in the Apps page, and replaced the single toggle with filter chips (`All` / `Customized` / `Refresh` / `Stylus` / `Audio`).
- **Dashboard summaries & filter**: added live status summaries for Netflix HDR, System Font, Global Search, and LHDC allowlist, plus an `Active only` filter switch.
- **Recovery tools**: added one-click sanitized diagnostic report generation & clipboard copy (no tokens, ESN or accounts) and one-click Vector scope sync across core + installed target apps.
- **Quick Search performance**: cached launcher app list and icons across opens in process memory with a package-change broadcast watcher (`ACTION_PACKAGE_*`) for instant launches.
- **Hook cleanup**: consolidated duplicated `SystemProperties` reflection, `Firmware` checks, and `system_server` loader guards from all 5 Xposed `ModuleEntry` classes into `core/HookSupport`.
- **Docs**: updated `README.md`, `CHANGELOG.md`, and `docs/VERIFICATION.md` to current fork state (both permanent and temporary KernelSU root).

## 1.4.4 (2026-12-25)
- **Shared `core/VectorCli`**: eliminated duplicated Vector CLI wrappers and JSON/section parsers across 6 repositories and added a 5-second per-`RootExecutor` snapshot cache with automatic write invalidation.
- **Faster non-blocking UI**: added `FeatureHost.load()` with a non-blocking top progress bar and page-generation guard in `MainActivity`, reused a shared daemon pipe pool in `RootExecutor`, and switched `GoogleFeature.dashboard()` to a lightweight `getprop`-only read.
- **Permanent & temporary root detection (`core/RootMode`)**: reads `ksud debug info` (`late_load: false/true`) to recognize permanent KernelSU root (offering confirmed `Full reboot…` alongside `Soft reboot…` in Recovery) while failing safe to soft-reboot-only on temporary or unknown root.

## 1.4.3 (2026-12-25)
- **Theme Store status**: separated in-app (`ThemeStore: ready (`) vs `system_server` (`ThemeStore: ready in system`) hook readiness and triggered soft-reboot hints when turning on `noupdate` before the system guard loads.
- **System Font boot safeguard**: made `font.sh` cold-boot auto-apply (`post-fs-data.d`) opt-in for permanent root (auto-creating `/data/adb/post-fs-data.d` with readback verification) and guarded by a `boot-pending` / `service.d` boot-loop tripwire, while keeping temporary-root cold-reboot stock restore intact.
- **Updater hardening**: fail-closed SHA-256 verification, GitHub host re-validation on every redirect hop, and self-install cleanup + automatic reopen.
- **Performance & firmware**: cached parsed XML packages in `StylusRepository`, added `RowHolder` view recycling in `AppsFeature`, and added `OPD2515_17.0.1.201(CN01)` to `Firmware` tested builds.

## 1.4.2 (2026-12-23)
- Hardened Xposed hooks (`GlobalSearchHooks` intent resolution, `StylusModuleEntry` off-UI UAH `HandlerThread`, `ThemeStoreModuleEntry` fail-open `PackageManagerException`, `VisibleCircleBridge` Object methods, `LauncherDexScanner` opcode table & bounds checks, `FontInspector` XML validation).

## 1.4.1 (2026-12-23)
- Reset ColorOS 17 `boot_monitor_service` / `BootProtector` counters on soft reboot (and via `emulated-soft-reboot.d`) and guarded Play Store from `pms_restore` special safe mode in `AppGuardHooks`.

## 1.4.0 (2026-12-22)
- Added HeyTap Theme Store structural DEX hooks (`region`, `local`, `trial`, `noupdate`) plus `system_server` `PackageInstaller` update guard.

## 1.3.0 (2026-12-20)
- Added per-app low-latency stylus optimization (`sys_touch_scene_config.xml` + VRR VSync phase offset + optional UAH 157 boost) and built-in Spotlight Global Search replacement (`QuickSearchActivity` with Korean Choseong search, calculator, and settings shortcuts).

## 1.2.9 (2026-12-18)
- Added bind-mount System Font changer with XML fallback patching (`SystemFontRepository` / `FontInspector`) and `wolfdate25/ember` in-app GitHub updater.

## 1.2.8 (2026-12-16)
- Added Netflix HDR10 / Dolby Vision per-app identity spoof (`NetflixSpoof`) and persistent local release signing configuration.

## 1.2.7 (2026-12-14)
- ColorOS 17.0.1 Circle to Search (`LauncherDexScanner`, `VisibleCircleBridge`) and corner-swipe assistant, stale `vectord` cleanup & UAPI mismatch fallback on soft reboot, granular media volume, Volume-Up key suppressor + QS tile, and Developer options persistence.
