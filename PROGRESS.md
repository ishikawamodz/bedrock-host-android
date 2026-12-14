# PROGRESS

Read this first on every fresh chat. Update the checklist, directory map, and notes at the end of every milestone.

## Milestones

- [x] **M0 — `chore/env-setup`**: branch + git identity, lean Android skills (`.agents/skills/` ↔ `.claude/skills/`),
      `CLAUDE.md`/`GEMINI.md`, ignore files, this tracker, build-environment probe.
- [x] **M1 (Prompt 1B-1) — `feat/m1-scaffold-ci`**: repo hygiene sync, Gradle `8.13` wrapper + AGP `8.13.2` / Kotlin `2.3.21` / Compose BOM `2026.05.01` scaffold, `minSdk 28` / `compileSdk 36` / `targetSdk 28`, `arm64-v8a`, `useLegacyPackaging`, `ExpiredTargetSdkVersion` lint off, public-safe signing, Soft Graphite & Cobalt M3 theme + `tnum` typography, `core/model/`, `runtime/` interfaces (`RuntimeEngine`, `RuntimeProvider`, `ServerEngineAdapter`), edge-to-edge `MainActivity`, unit tests, and GitHub Actions (`build-runtime-assets.yml` + `android-ci.yml`).
- [x] **M2 (Prompt 1B-2) — `feat/m2-runtime-engine` (Runtime, Service, BDS & Networking Core)**:
      `ArtifactManifest` pinned to published `runtime-assets-v1` digests; `ArchiveExtractor` (pure-Kotlin Apache Commons Compress Tar/Zip Slip–safe extraction, logical symlink-parent guard, Ubuntu virtual-root symlinks, byte-copied hardlinks, bomb caps, `0755`/`0644` bit stripping); `RuntimeProvisioner` (streaming HTTPS + constant-time `MessageDigest.isEqual` + on-demand `playitd` `0700`); `ProotRuntimeEngine` + `BedrockVanillaAdapter` (rootfs hygiene, sanitized guest env, Box64 v0.4.4 `BALANCED`/`FAST`/`SAFE` presets, auto-seccomp `PROOT_NO_SECCOMP=1` fallback, one-shot diagnostics & redaction); `StdinCommandSanitizer`, `ConsoleRingBuffer` (2,000-line O(1) parsers + throttled snapshots), `CrashWatchdog` (`137` LMKD vs Phantom Process Killer, `139` cache wipe + `SAFE` retry, 3-in-5m halt), `ServerManager`, `ServerForegroundService` (`specialUse` API 34+ guard, immutable PendingIntents, chronometer notification, WakeLock/WifiLock), read-only cold-Flow `DeviceTelemetryRepository`; `BdsVersionManager` (Mojang + Bedrock-OSS catalogs, Akamai headers + HTTP/1.1 retry fallback, Zip Slip check, `worlds/` pre-upgrade zip backup + strict user-data preservation) & `ServerPropertiesStore` (lossless parser + Vanilla-Safe diff optimizer); `NetherNetConfigValidator`, `NetworkDiagnosticsManager`, and `PlayitTunnelManager` (`0600` TOML secret, native launch + DNS-only PRoot fallback). **Verified 49/49 unit tests, 0 lint errors, 0 Kotlin warnings, `:app:assembleDebug` green.**
- [ ] **M3 — Compose UI & Server Management Shell**: Server list & `ServerRepository` persistence (DataStore/JSON), Setup & Provisioning wizard (runtime download + `runSelfCheck()` + BDS version installer), Dashboard (Status, Start/Stop, **Copy Address pill only** — zero QR/ZXing), Live Console screen (`ConsoleRingBuffer.observeSnapshots()` + `StdinCommandSanitizer` + quick actions), Vanilla-Safe config sheet, Diagnostics report exporter.
- [ ] **M4 — Networking Polish & Optional Web Panel (M4B optional/deferred)**: Playit setup & dual-tunnel UI wiring, LAN IPv4 drift prompt + manual `checkPublicIpAndReachability()` button, `/v1/join` health indicator; optional/deferred hardened Ktor web panel (M4B).
- [ ] **M5 — Storage, OLED Mode & Release Prep**: `ServerDocumentsProvider` (canonical containment under `filesDir/servers/` + live LevelDB write-lock via `ServerManager.isLiveLockedPath`), `.mcpack`/`.mcaddon`/`.mcworld` import using `ArchiveExtractor`, OLED Desk Host Mode, UI card telemetry (`DeviceTelemetryRepository` collected via `SharingStarted.WhileSubscribed(0)` + `collectAsStateWithLifecycle(Lifecycle.State.RESUMED)`), release build verification.

## Directory map

```
.
├── .agents/skills/                          # Agent skills (source of truth) + README.md provenance
├── .claude/skills/                          # Relative symlinks → .agents/skills/*
├── .github/workflows/
│   ├── android-ci.yml                       # Unit tests, lintDebug, assembleDebug, optional jniLibs 16KB check
│   └── build-runtime-assets.yml             # PRoot+talloc (NDK r27c), Box64 v0.4.4+Ubuntu 24.04 rootfs, Playit v2.1.0, release publisher
├── CLAUDE.md                                # 1-line pointer to GEMINI.md and PROGRESS.md
├── GEMINI.md                                # Single source of truth for agent & build rules
├── LICENSE                                  # MIT License
├── THIRD_PARTY_NOTICES.md                   # PRoot+talloc GPL-3.0-or-later ProcessBuilder boundary, Box64, Playit, Ubuntu notices
├── PROGRESS.md                              # This tracker
├── .gitignore  .claudeignore  .geminiignore
├── gradlew  gradlew.bat  gradle.properties  # Gradle 8.13 wrapper & project settings
├── settings.gradle.kts  build.gradle.kts
├── gradle/
│   ├── libs.versions.toml                   # Pinned AGP 8.13.2, Kotlin 2.3.21, Compose BOM 2026.05.01, deps
│   └── wrapper/
└── app/
    ├── build.gradle.kts                     # arm64-v8a, minSdk 28 / targetSdk 28 / compileSdk 36, public-safe signing
    ├── proguard-rules.pro                   # kotlinx.serialization keeps (core.model & bds)
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml          # specialUse ServerForegroundService, signature receiver perm, network_security_config
        │   ├── res/
        │   │   ├── drawable/                # ic_launcher_foreground, ic_launcher_background, ic_stat_bedrock_host
        │   │   ├── values/                  # Soft Graphite dark theme, strings, notification/FGS labels
        │   │   └── xml/                     # network_security_config.xml (cleartext localhost/127.0.0.1 only)
        │   └── java/com/ishikawamodz/bedrockhost/
        │       ├── bds/                     # BdsVersionModels, ServerPropertiesStore, BdsVersionManager
        │       ├── core/model/              # ServerType, Box64Preset, NetworkMode, ServerState, ServerInstance, RuntimeDiagnostics
        │       ├── core/theme/              # Soft Graphite & Cobalt M3 palette, Typography + tnum numeric styles
        │       ├── network/                 # NetherNetConfigValidator, NetworkDiagnosticsManager, PlayitTunnelManager
        │       ├── runtime/                 # ArtifactManifest, ArchiveExtractor, PosixOps, RuntimeProvisioner, ProotRuntimeEngine, BedrockVanillaAdapter + interfaces
        │       ├── service/                 # StdinCommandSanitizer, ConsoleRingBuffer, CrashWatchdog, ServerManager, ServerForegroundService
        │       ├── telemetry/               # DeviceTelemetryRepository (strictly read-only cold Flows)
        │       └── ui/                      # Edge-to-edge MainActivity & HostScaffoldShell
        └── test/java/com/ishikawamodz/bedrockhost/
            ├── bds/                         # BdsVersionManagerTest, ServerPropertiesStoreTest
            ├── core/                        # CoreModelsTest, ThemePaletteTest
            ├── network/                     # NetherNetAndDiagnosticsTest, PlayitTunnelManagerTest
            ├── runtime/                     # JvmPosixOps, ArtifactManifestTest, RuntimeProvisionerAndArchiveTest, Box64AndProotEngineTest
            └── service/                     # StdinCommandSanitizerTest, ConsoleRingBufferTest, CrashWatchdogAndServerManagerTest
```

## Build environment probe (M0, 2026-12-12, cloud VM x86_64)

| Tool | Result |
|---|---|
| `java -version` | OpenJDK 21.0.13 (`JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`) |
| `gradle` | `/usr/share/gradle/bin/gradle` — Gradle 8.8 (use `./gradlew` via `gradle_run.py`) |
| `sdkmanager` / `adb` | `/opt/android-sdk/cmdline-tools/latest/bin/sdkmanager`, `/opt/android-sdk/platform-tools/adb` |
| `curl` / `unzip` / `sha256sum` / `readelf` | present |
| `$ANDROID_HOME` | `/opt/android-sdk` |
| SDK platforms | `android-34`, `android-35`, `android-36` |
| SDK build-tools | `33.0.2`, `34.0.0`, `35.0.0` |

## Handoff Notes for Milestone 3

1. **Published native assets (`runtime-assets-v1`):** Release `runtime-assets-v1` is live on GitHub with all 6 assets (`libproot.so`, `libproot_loader.so`, `ubuntu-24.04-bds-rootfs-arm64.tar.gz`, `playitd-linux-aarch64`, `SHA256SUMS`, `runtime-manifest.json`), and digests/sizes are pinned in `ArtifactManifest.kt`. CI (`android-ci.yml`) fetches `libproot.so` + `libproot_loader.so` into `jniLibs/arm64-v8a/` automatically during builds.
2. **Engine & service boundaries ready for UI wiring:**
   - Instantiate `RuntimeProvisioner` with `OkHttpArtifactDownloader(okHttpClient)` and `ProotRuntimeEngine` for first-run rootfs setup + `runSelfCheck()`.
   - Start/stop hosting via `ServerForegroundService.createStartIntent(...)` / `createStopIntent(...)` (using `ContextCompat.startForegroundService`), and observe live state via `ServerManagerRegistry.getOrNull()` (or bind a shared DI holder in `Application`).
   - Collect `ConsoleRingBuffer.observeSnapshots()` ONLY while the Console screen is visible, and route all console inputs & quick actions through `ServerManager.sendCommand(...)` (`StdinCommandSanitizer`).
   - Remember **Copy Address pill only** (zero QR / ZXing) and collect `DeviceTelemetryRepository` **only** inside visible Compose telemetry cards via `SharingStarted.WhileSubscribed(0)` + `collectAsStateWithLifecycle(Lifecycle.State.RESUMED)`.
3. **Important implementation details preserved:**
   - `ArchiveExtractor.extractZip()` uses Commons Compress `ZipFile` (central-directory metadata) so `unixMode` and `isUnixSymlink` are accurately enforced, and `safeResolve()` checks `assertNoSymlinkParents()` on the un-canonicalized logical path before `canonicalFile` to catch symlink-then-file chains.
   - `DeviceTelemetryRepository.observeBattery()` uses `ContextCompat.RECEIVER_EXPORTED` on `ACTION_BATTERY_CHANGED` (system-protected sticky broadcast; avoids Android 15+ OEM drops on `RECEIVER_NOT_EXPORTED`), while `${applicationId}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` is declared in `AndroidManifest.xml` for internal receivers.

## Notes

- `targetSdk` stays at 28 forever (W^X exec of rootfs libraries). See `GEMINI.md`.
- `.so` binaries, BDS zips, rootfs tarballs, `runtime-cache/`, worlds/packs, and all keystores (`*.keystore`, `*.jks`, `keystore.properties`, `signing/`) are git-ignored (public-repo safe).
- Direct `repo1.maven.org` requests from this VM can hit HTTP 429; Gradle build scripts include Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) before `mavenCentral()`.
