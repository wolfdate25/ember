#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
OUT=build/jvm-tests
mkdir -p "$OUT"
javac -d "$OUT" core/src/main/java/dev/mokomis/oppopilot/core/RootExecutor.java core/src/main/java/dev/mokomis/oppopilot/core/Shell.java core/src/main/java/dev/mokomis/oppopilot/core/PropStore.java core/src/main/java/dev/mokomis/oppopilot/core/BootHook.java core/src/main/java/dev/mokomis/oppopilot/core/DexReader.java core/src/main/java/dev/mokomis/oppopilot/core/Firmware.java core/src/main/java/dev/mokomis/oppopilot/core/AppUpdate.java core/src/main/java/dev/mokomis/oppopilot/core/CheckResult.java core/src/main/java/dev/mokomis/oppopilot/core/VectorCli.java core/src/main/java/dev/mokomis/oppopilot/core/RootMode.java core/src/main/java/dev/mokomis/oppopilot/core/KoreanMatcher.java features/audio/src/main/java/dev/mokomis/oppopilot/audio/Policy.java features/display/src/main/java/dev/mokomis/oppopilot/display/RefreshRuleKey.java features/display/src/main/java/dev/mokomis/oppopilot/display/DisplayRepository.java features/display/src/main/java/dev/mokomis/oppopilot/display/NetflixHdrSettings.java features/display/src/main/java/dev/mokomis/oppopilot/display/NetflixHdrRepository.java features/display/src/main/java/dev/mokomis/oppopilot/display/NetflixHevcDex.java features/display/src/main/java/dev/mokomis/oppopilot/display/FontInspector.java features/display/src/main/java/dev/mokomis/oppopilot/display/SystemFontRepository.java features/wifi/src/main/java/dev/mokomis/oppopilot/wifi/WifiDriverPatch.java tests/WifiDriverPatchTest.java core/src/main/java/dev/mokomis/oppopilot/core/AssetSource.java features/google/src/main/java/dev/mokomis/oppopilot/google/GoogleSettings.java features/google/src/main/java/dev/mokomis/oppopilot/google/GoogleRepository.java features/google/src/main/java/dev/mokomis/oppopilot/google/GlobalSearchSettings.java features/google/src/main/java/dev/mokomis/oppopilot/google/GlobalSearchRepository.java features/google/src/main/java/dev/mokomis/oppopilot/google/search/KoreanMatcher.java features/google/src/main/java/dev/mokomis/oppopilot/google/search/ExpressionEvaluator.java features/audio/src/main/java/dev/mokomis/oppopilot/audio/LhdcRepository.java features/audio/src/main/java/dev/mokomis/oppopilot/audio/AudioSettings.java features/audio/src/main/java/dev/mokomis/oppopilot/audio/VolumeRepository.java features/stylus/src/main/java/dev/mokomis/oppopilot/stylus/StylusSettings.java features/stylus/src/main/java/dev/mokomis/oppopilot/stylus/TouchScenePolicy.java features/stylus/src/main/java/dev/mokomis/oppopilot/stylus/StylusRepository.java features/themestore/src/main/java/dev/mokomis/oppopilot/themestore/ThemeStoreSettings.java features/themestore/src/main/java/dev/mokomis/oppopilot/themestore/ThemeStoreRepository.java features/themestore/src/main/java/dev/mokomis/oppopilot/themestore/ThemeDex.java features/themestore/src/main/java/dev/mokomis/oppopilot/themestore/ThemeAnchors.java tests/ThemeStoreTest.java tests/StylusTest.java tests/AudioVolumeTest.java tests/GoogleTest.java tests/GlobalSearchTest.java tests/LhdcTest.java tests/PolicyTest.java tests/RootExecutorTest.java tests/DisplayTest.java tests/NetflixHdrTest.java tests/SystemFontTest.java tests/FirmwareTest.java tests/AppUpdateTest.java tests/ShellLockTest.java core/src/main/java/dev/mokomis/oppopilot/core/PackageSwitch.java tests/PackageSwitchTest.java tests/VectorCliTest.java tests/RootModeTest.java tests/CoreRefactorTest.java
java -cp "$OUT" dev.mokomis.oppopilot.audio.PolicyTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.RootExecutorTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.DisplayTest
java -cp "$OUT" dev.mokomis.oppopilot.display.NetflixHdrTest
java -cp "$OUT" dev.mokomis.oppopilot.display.SystemFontTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.FirmwareTest
java -cp "$OUT" dev.mokomis.oppopilot.google.GoogleTest
java -cp "$OUT" dev.mokomis.oppopilot.google.GlobalSearchTest
java -cp "$OUT" dev.mokomis.oppopilot.audio.LhdcTest
java -cp "$OUT" dev.mokomis.oppopilot.audio.AudioVolumeTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.ShellLockTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.PackageSwitchTest
java -cp "$OUT" dev.mokomis.oppopilot.wifi.WifiDriverPatchTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.AppUpdateTest
java -cp "$OUT" dev.mokomis.oppopilot.stylus.StylusTest
java -cp "$OUT" dev.mokomis.oppopilot.themestore.ThemeStoreTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.VectorCliTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.RootModeTest
java -cp "$OUT" dev.mokomis.oppopilot.tests.CoreRefactorTest
