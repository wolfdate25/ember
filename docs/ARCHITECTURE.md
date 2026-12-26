# Architecture

## Boundaries

- `app`: navigation, operation hosting, model-variant feature filtering (`FeatureRegistry`), shared Apps catalogue, Overview and Recovery. MainActivity knows the registry, not device commands. AppsFeature composes the public audio/display/stylus repositories.
- `core`: Feature/FeatureHost contracts (including `Feature.supports(Firmware.Variant)`), `Firmware` single-source model/SDK/ColorOS gates (`OPD2515` CN / `OPD2516` Global), `RootMode` permanent vs temporary KernelSU detection, `Shell` quoting/staging/guards/`ksud`+`busybox` resolution, `PropStore` atomic readback/rollback property helpers, `BootHook` fail-closed SHA-256/marker boot-script helpers, `VectorCli` shared CLI wrapper with 5s snapshot cache, `HookSupport` shared Xposed utilities, `DexReader` pure-Java lazy binary-search DEX parser, `KoreanMatcher`, `AppUpdate`, the design system (`Views`, semantic dark/light colors), `AssetSource`, and `RootExecutor`. All core logic and repositories run in JVM tests without an Android Activity.
- `features/audio`: full-document policy editor and online-override lifecycle. Reuses the established root backup store so migration cannot overwrite the original baseline. Also the LHDC v3 allowlist (`LhdcRepository`, `lhdc.sh`): the Bluetooth interop list rebuilt from the stock file with chosen address prefixes and bind-mounted over it. And two system_server volume hooks (`hook/AudioModuleEntry`, a third Vector entry class in Ember's module, scope: System Framework): finer media-volume stepping (rescales `AudioService.rescaleStep`) and disabling the Volume-Up key (consumes it in `PhoneWindowManager.interceptKeyBeforeQueueing`). Both are gated by root-set `persist.ember.audio.*` properties (`AudioSettings`, `VolumeRepository`) read live, so either toggle applies once the hook has loaded; the app's `VolumeUpTileService` quick-settings tile flips the same Volume-Up property.
- `features/display`: refresh rule mapping/repository and the Vector entry point. Hook metadata is packaged by app; libxposed is compile-only. All firmware methods resolve before hooks install; partial hook installation is undone on an ordinary setup failure.
- `features/wifi`: capability configuration and driver lifecycle are separate repositories. Nontrivial boot/install/recovery logic is in readable shell assets. The no-multi-link patch offsets are found in-process from the tablet's own driver (`WifiDriverPatch`); the driver bytes are generated on-device and never shipped. Any ColorOS 17 build whose driver keeps the expected shape is supported.
- `features/gpu`: manual sysfs control and an optional one-shot root boot script. No Android foreground watcher.
- `features/controller`: root service lifecycle, bounded localhost protocol client, native C daemon and its reproducible NDK asset build.
- `features/google`: Google Integrations, merged from ColorCTS. `GoogleRepository` writes root-only `persist.ember.google.*` properties; `hook/GoogleModuleEntry` is a second Vector entry class in Ember's module (scope: System Framework, System UI, System Launcher, Google) that reads them. A switch's hooks install only when it was on as the process started and pass through once it's turned off, so OFF is immediate and ON needs a soft reboot.
- `features/themestore`: HeyTap Theme Store (`com.heytap.themestore`) hooks. `ThemeStoreRepository` writes root-only `persist.ember.themestore.{region,local,trial,noupdate}` properties and manages Vector's scope for `com.heytap.themestore`; `hook/ThemeStoreModuleEntry` is a Vector entry class in Ember's module (scope: System Framework and `com.heytap.themestore`) that reads the APK via `PackageLoadedParam.getApplicationInfo().sourceDir`, skips irrelevant DEX files by raw byte prefilter, and structurally resolves R8-obfuscated targets (`ThemeDex`, `ThemeAnchors`) with fail-safe uniqueness checks. Enabled switches install at Theme Store startup and re-check their properties live, so OFF applies immediately and ON applies on the next Theme Store launch. `noupdate` also installs two `PackageInstallerService` / `PackageInstallerSession` hooks in system_server once at module load; they re-check the property live and reject install sessions for `com.heytap.themestore` whose installer is neither root nor shell (adb), so that part needs one soft reboot after Ember is first loaded.
- `features/updates`: blocks ColorOS system updates by disabling the update app (registered first so it leads the dashboard), and updates Ember itself from GitHub releases (`AppUpdater`; pure version/parse logic in `core/AppUpdate`). Self-update verifies the APK's SHA-256 and that it is signed by the running app's own certificate before a root `pm install -r`; the dashboard shows a dismissible update banner (rendered by Overview, not a `DashboardControl`).
- `features/tools`: optional wireless-debug recovery. Adding this independent module required a registry entry and Gradle dependency, not changes to the main activity or root transport.

Feature modules depend only on core. There is no feature-to-feature dependency, downloaded script/plugin loader, global tuning preset, custom client code or cloud service. This is a deliberately small Android-platform implementation; moving to another UI toolkit does not require rewriting the repositories.

## Operation flow

Screen → FeatureHost confirmation → serialized worker → repository → shared RootExecutor → compatibility/ownership guard → feature lock and staged write → readback/recovery → result.

- RootExecutor uses independent stdin/stdout workers, an output bound and a whole-process timeout. A preflight failure's diagnostic survives an early-closing input pipe. A timeout is not a claim that every privileged descendant rolled back; the UI directs the user to inspect recovery markers.
- Shell.quote handles external text. Package identifiers, frequencies, action values and controller settings are allowlisted before interpolation.
- AssetSource makes script/native payload input injectable; the Android adapter reads packaged assets and the integration harness reads the same source/generated assets.
- FeatureHost keeps long operations off the UI thread and blocks overlapping controls. Root-side locks also guard operations across process/UI lifetimes; Wi-Fi capability and driver work share one lock.
- View creation does not write state, grant permissions, change root preferences or start optional services.
- Operation history records labels/outcomes locally, not root outputs, tokens or device identifiers.

## Dual-root reboot semantics (`RootMode`)

Ember supports both **permanent KernelSU root** (`init_boot` patched, `late_load: false`) and **temporary KernelSU root** (Shark-en / TimerRoot late-load, `late_load: true`).

- `Shell.softReboot` resolves `ksud` (`/data/adb/ksud` or `/data/adb/ksu/bin/ksud`), resets ColorOS 17's `boot_monitor_service` / `BootProtector` restart counters (and installs `/data/adb/emulated-soft-reboot.d/oppopilot-boot-monitor.sh`), stops lingering `vectord`, and runs `ksud soft-reboot` (falling back to BusyBox standalone emulated soft reboot if `ksud` UAPI mismatches the loaded kernel module).
- Features never reboot on their own: a change that needs one calls `FeatureHost.softRebootPending(reason)`, showing a dismissible banner and indicator on Soft reboot.
- `Shell.fullReboot` is strictly gated on `RootMode.Mode.PERMANENT` (confirmed `late_load: false`) and explicit user confirmation in Recovery; on temporary or unknown root modes, Ember fails safe to soft-reboot-only so root is never silently lost.

## Persistent state and ownership

| Area | State | Behavior |
|---|---|---|
| Audio | Existing `/data/oplus/multimedia/opd2515-audio-manager` | Original override, stock hash and expected current hash. Conflicting writes and incomplete transactions stop later writes. |
| Refresh | Existing `persist.opdrr.*` properties | Compatible with the old hook. Known collisions in the loaded launcher catalogue stop writes; namespace migration is future work. |
| Wi-Fi | `/data/adb/oppopilot/wifi` | Original boot backup; exact patched driver; choices, pending marker and boot-specific last-load record. Files are root-owned and not exposed to app storage. |
| Controller | `/data/adb/oppopilot/controller` | Native asset, private runtime token, original config/boot backups and supervisor metadata. Existing daemon config remains at its legacy path for compatibility. |
| GPU | `/data/adb/oppopilot/gpu` | Optional startup frequency and known boot hash. Manual original values also retained under the manager root. |
| Google | `persist.ember.google.{cts,hold,delay,hotword,powerkey,guard}` | Root-only properties; unset or invalid values read as defaults (all switches off). Writes are refused while ColorCTS is enabled in Vector. Import from ColorCTS reads its private `settings.xml` through root. Hey Google also sets/clears `voice_interaction_service` when it is Google's. |
| Theme Store | `persist.ember.themestore.{region,local,trial,noupdate}` | Root-only properties; unset or invalid values read as off. Turning a switch on stops `com.heytap.themestore` so the hook installs on next launch; turning off applies live. `noupdate`'s install guard lives in system_server: installed once at module load, gated live by the property. |
| System font | `/data/adb/oppopilot/fonts`, `/data/format_unclear/font/.sys_stage`, optional `post-fs-data.d` + `service.d` | Staged font & validated patched XMLs; live bind mounts read from `/data/format_unclear/font/.sys_stage` so `/data/adb` never appears in app `mountinfo`. Cold-boot auto-apply is opt-in and guarded by a `boot-pending` tripwire cleared after `sys.boot_completed=1`. |
| LHDC | `/data/adb/oppopilot/lhdc`, `/data/format_unclear/bt_interop`, `post-fs-data.d/oppopilot-lhdc.sh`, `service.d/oppopilot-lhdc.sh` | Prefix list, built interop list mirrored to `/data/format_unclear/bt_interop` for GMS-safe bind mounting, helper SHA, and `boot-pending` tripwire. Refused while the `lhdc_allowlist` KernelSU module is enabled or another tool's bind is on the file; failed readback restores the previous list. The stock file is never modified. |
| System updates | `/data/adb/oppopilot/updates/disabled` | Records whether Ember disabled `com.oplus.ota`. Turning the block off re-enables the update app however it was disabled, as an explicit user choice. |
| Breeno | `/data/adb/oppopilot/google/breeno-disabled` | Breeno packages Ember disabled because a Google assistant switch was on. Only these are re-enabled automatically; packages disabled outside Ember are left alone (`core/PackageSwitch`). |
| Developer tools | `/data/adb/oppopilot/developer` | Prior helper backup and staged boot metadata. Current debugging switch is separate from boot/reconnect policy. |

Unknown boot-file changes are not overwritten silently. Root-side backups survive APK removal. Normal script failures have rollback paths where implemented; abrupt death/power loss can leave retained markers/locks requiring deliberate recovery. These files are not a power-loss-proof database.

## Status and restart semantics

- Audio policy eligibility is not observed stream selection; raw requires audio restart, MMAP requires reboot.
- Refresh properties are not proof of an active hook or rendered frame rate. Report the display observation separately.
- Driver staging is not loading. A known module load plus wlan0 existence is not network association; inspect Android's Wi-Fi state separately.
- `loaded-boot` records the last manager-verified load in this boot; another root tool can still change the running driver afterwards.
- Thermal command submission is not threshold readback; no verified firmware readback exists here.
- Native daemon update stages an executable by rename; Start/reboot activates it. Physical rumble requires the controller and a human/hardware observation.
- GPU startup and debug boot helpers are optional. Staging their script is not a passed reboot test.

## Update strategy

Driver/controller backend update controls preserve choices and original baselines while staging new scripts/binaries. They do not pretend a running kernel module or native executable was replaced merely because a file changed. Keep script-format/protocol changes backward-compatible or add a deliberate state migration before changing stored formats. Retain source provenance and compatible licensing.

## Setup checklist

On first start (and from Recovery) MainActivity shows `SetupChecklist` before the main screens. It runs the app's base `Requirement`s (supported device, a KernelSU-based root manager, root granted, KernelSU active) and then every feature's `requirements()`, in order, on the shared worker. Checks are read-only and may return MET, MISSING or UNKNOWN (for example, when root isn't available yet or a log has rolled over). Items not met show why they matter, directions, an official download link and a shortcut to KernelSU. Proceed is always available; with required items missing it asks first. Completion is stored locally (`ui` preferences, `setup.v1`).

## Design system and explanations

The app opens in dark mode; a toggle in the navigation switches to light and is remembered. MainActivity applies the choice as a night-mode configuration override, so `values-night` colors and themes (including dialogs) follow it. Features use only the semantic `op_*` colors and `Views` components, so both themes stay consistent.

Every fix is described once, by its owning feature, as a `Fix`: a one-line summary, the problem, how Ember fixes it, and caveats including what is unverified. Feature pages show it in a `fixCard` above that fix's status and controls; dashboard cards show the summary as "Fixes: …". Explanations must not claim an improvement that has not been measured.

Navigation is a side rail on screens at least 600 dp wide and scrollable tabs below that. Page content is capped at a readable width. Long operations show a blocking progress card naming the operation; confirmations name the action on their button; failures explain what to do next.

## Dashboard contract

Each Feature may contribute DashboardControl snapshots through its dashboard method. Reads and actions stay inside the owning feature module. The app groups cards by feature under a count of active, off and unknown controls, and renders responsive cards with a text-labeled state pill (green ON, red OFF, gray unknown or per app), the problem each control fixes, green/red switches and links to the feature page. Confirmations precede mutations; switches keep the prior state until the operation finishes and snapshots are read again. Failures in one feature produce an unknown card without hiding other feature states. Per-app audio and display rules link to Apps instead of presenting a global override.

MainActivity supplies serialized work and navigation through FeatureHost.openFeature. The Apps page loads on construction, uses a weighted full-height list, filters locally, and exposes per-row refresh selection and audio eligibility. Shared visual helpers keep detailed feature pages consistent; those pages read status on entry as well.
