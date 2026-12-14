# PROGRESS

Read this first on every fresh chat. Update the checklist, directory map, and notes at the end of every milestone.

## Milestones

- [x] **M0 — `chore/env-setup`**: branch + git identity, lean Android skills (`.agents/skills/` ↔ `.claude/skills/`),
      `CLAUDE.md`/`GEMINI.md`, ignore files, this tracker, build-environment probe.
- [x] **M1 (Prompt 1B-1) — `feat/m1-scaffold-ci`**: repo hygiene sync, Gradle `8.13` wrapper + AGP `8.13.2` / Kotlin `2.3.21` / Compose BOM `2026.05.01` scaffold, `minSdk 28` / `compileSdk 36` / `targetSdk 28`, `arm64-v8a`, `useLegacyPackaging`, `ExpiredTargetSdkVersion` lint off, public-safe signing, Soft Graphite & Cobalt M3 theme + `tnum` typography, `core/model/`, `runtime/` interfaces (`RuntimeEngine`, `RuntimeProvider`, `ServerEngineAdapter`), edge-to-edge `MainActivity`, unit tests, and GitHub Actions (`build-runtime-assets.yml` + `android-ci.yml`).
- [x] **M2 (Prompt 1B-2) — `feat/m2-runtime-engine` (Runtime, Service, BDS & Networking Core)**:
      `ArtifactManifest` pinned to published `runtime-assets-v1` digests; `ArchiveExtractor` (pure-Kotlin Apache Commons Compress Tar/Zip Slip–safe extraction, logical symlink-parent guard, Ubuntu virtual-root symlinks, byte-copied hardlinks, bomb caps, `0755`/`0644` bit stripping); `RuntimeProvisioner` (streaming HTTPS + constant-time `MessageDigest.isEqual` + on-demand `playitd` `0700`); `ProotRuntimeEngine` + `BedrockVanillaAdapter` (rootfs hygiene, sanitized guest env, Box64 v0.4.4 `BALANCED`/`FAST`/`SAFE` presets, auto-seccomp `PROOT_NO_SECCOMP=1` fallback, one-shot diagnostics & redaction); `StdinCommandSanitizer`, `ConsoleRingBuffer` (2,000-line O(1) parsers + throttled snapshots), `CrashWatchdog` (`137` LMKD vs Phantom Process Killer, `139` cache wipe + `SAFE` retry, 3-in-5m halt), `ServerManager`, `ServerForegroundService` (`specialUse` API 34+ guard, immutable PendingIntents, chronometer notification, WakeLock/WifiLock), read-only cold-Flow `DeviceTelemetryRepository`; `BdsVersionManager` (Mojang + Bedrock-OSS catalogs, Akamai headers + HTTP/1.1 retry fallback, Zip Slip check, `worlds/` pre-upgrade zip backup + strict user-data preservation) & `ServerPropertiesStore` (lossless parser + Vanilla-Safe diff optimizer); `NetherNetConfigValidator`, `NetworkDiagnosticsManager`, and `PlayitTunnelManager` (`0600` TOML secret, native launch + DNS-only PRoot fallback). **Verified 49/49 unit tests, 0 lint errors, 0 Kotlin warnings, `:app:assembleDebug` green.**
- [x] **M3 — `feat/m3-core-panel-ui` (Core Panel UI, Telemetry, OLED Mode, Console & Players, Versions, Config, Networking/Setup)**:
      `BedrockHostApplication` + `AppContainer` (zero startup launches/polling); `ServerRepository` (DataStore + in-memory store, canonical `filesDir/servers/` containment, multi-server Create/Switch/Rename/Delete); `PlayerConfigStore` (`allowlist.json` & `permissions.json` atomic store); `VisibilityGatedTelemetrySource` (`SharingStarted.WhileSubscribed(0, 0)`) collected strictly inside visible `HardwareTelemetryCard` via `collectAsStateWithLifecycle(Lifecycle.State.RESUMED)`; edge-to-edge `HostRootScreen` + `ServerSwitcherSheet` (`window.isNavigationBarContrastEnforced = false`, `WindowInsetsRulers.Ime` + `fitInside`); `DashboardScreen` (Start/Stop/Restart controls, live status pill incl. `Degraded: No Seccomp` & `Crash Halted`, **Copy Address pill only** — zero QR/invites, one-shot Wi-Fi IPv4 drift banner, Android 13+ notification settings banner, watchdog banners, `RuntimeDiagnosticsSheet` with 1-tap sanitized `Copy Diagnostics`, `RuntimeSetupFlow` driving `RuntimeProvisioner` + `runSelfCheck()`); pitch-black `#000000` `OledDeskHostScreen` (brightness `0.01f`, `FLAG_KEEP_SCREEN_ON`, conditional `setSustainedPerformanceMode`, 60s burn-in shift, double-tap/hold-to-exit pocket guard, zero telemetry); `ConsoleAndPlayersScreen` (visibility-gated `observeSnapshots()`, search, `[Scripting]` filter, `StdinCommandSanitizer` input + quick chips, allowlist & XUID role editor + live online players); `VersionsScreen` (Official Latest + Bedrock-OSS releases, safe in-place upgrade confirmation with `worlds/` backup & DynaCache wipe notice); `ConfigScreen` (Visual/Raw lossless `server.properties` editor, Vanilla-Safe diff preview sheet, Box64 `FAST` data-loss warning gate, `BOX64_DYNAREC_PAUSE`, `--link2symlink`, manual `PROOT_NO_SECCOMP`, manual Clear DynaCache); `NetworkScreen` (`LAN Only` / `Port Forward` / `Playit.gg`, BDS `26.60+` NetherNet guide, numeric-IP Fixed UDP validation, `/v1/join` health badge, manual `checkPublicIpAndReachability()`, Playit `playitd` download + `0600` `playit.toml` secret + 2-tunnel helper) & `OsSurvivalScreen` (Battery, Recents lock, Android 12–16 PPK, Shizuku, Notifications). **Verified 57/57 unit tests (0 skipped), 0 lint errors, 0 Kotlin warnings, `:app:assembleDebug` green.**
- [x] **M3.5 (Hotfix + UI Polish) — `fix/m3-ui-polish-and-hash` & `fix/rootfs-sha256-identity-encoding` (Pin/Inject Rootfs SHA-256, `Accept-Encoding: identity` & Core Panel UI Polish)**:
      Wired `ArtifactManifest` to CI-injected `BuildConfig.ROOTFS_SHA256` / `BuildConfig.PLAYIT_SHA256` (with `23bf8e134b518bcae2f1fb8cb3615841b15443f0560bc8e0a68a91ab2e4426ca` default & `39,209,280` bytes for `ubuntu-24.04-bds-rootfs-arm64.tar.gz`), updated `OkHttpArtifactDownloader` to force `Accept-Encoding: identity` so OkHttp never transparently gunzips `.tar.gz` streams before SHA-256 hashing, and hardened `RuntimeProvisioner` streaming flush/zero-byte guards (`ArtifactManifestTest` + `RuntimeProvisionerAndArchiveTest` chunked `.tar.gz` test); decluttered `DashboardScreen` (elevated hero Server Control card, removed bottom `Runtime & Diagnostics` card and duplicate `OLED` button, converted Setup/BDS/Notification prompts to `CompactInlineBanner`, fixed `No BDS installed • Balanced` subtitle via `formatServerSubtitle`, tightened `CopyAddressPill` with `Copy` button + full unclipped IPv4:Port); fixed `ConfigScreen` `server.properties` toolbar (`Visual | Raw` on full-width row, `+ Key` and `Save` on dedicated row below with `maxLines = 1, softWrap = false`); fixed `RuntimeSetupFlow` (`Ready`/`Required`/`Failed`) and `RuntimeDiagnosticsSheet` title/badge clipping (`Modifier.weight(1f)` + `softWrap = false`); added transport-aware `ActiveNetworkInfo` (`NetworkCapabilities` `WIFI`/`CELLULAR`/`ETHERNET`/`OTHER`/`NONE`) and RFC 6598 `100.64.0.0/10` CGNAT classification in `NetworkDiagnosticsManager` + `NetworkAddressClassifier`, updating `NetworkScreen` and `DashboardViewModel` so cellular/CGNAT addresses never display as `Active Wi-Fi IPv4` or pollute Wi-Fi drift checks. **Verified 63/63 unit tests (0 skipped), `:app:lintDebug` 0 errors/warnings, `:app:assembleDebug` green.**
- [x] **M3.6 — `fix/m3-hang-and-ui-overhaul` (Runtime/Concurrency/Security/Data-Safety Fixes + Self-Check Persistence + Material 3 Overhaul)**:
      Fixed `ServerForegroundService` self-kill hang (attach `observeManagerState` after `startServer()` returns; ignore double-tap `ACTION_START` & pre-active states; `ACTION_STOP` notification label; `PendingIntent.getForegroundService` Stop action; 24/7 `PARTIAL_WAKE_LOCK` without 12h timeout; cold-start self-check hydration; `playitTunnelManager` stop on service stop/destroy); hardened `ServerManager` (`coroutineScope`-managed `activeStartJob` cancelled before `lifecycleMutex` in `stopServer()`, `CancellationException` cleanup, stale pre-start state ignoring, single `ServerEvent.Started`, isolated `dynaCacheDisabledForRecovery`, clearing one-shot recovery overrides on `Running`/clean stop); fixed `ProotRuntimeEngine` (eager channel pump so `exitCode` always resolves, 15s self-check timeout fallback, `dev/shm` + symlink-safe `resolv.conf`, `-b /proc:/proc` and `-b /dev/zero:/dev/zero`, SHA-256 marker content check in `probeDiagnostics()`, symlink-safe directory walk) & `BedrockVanillaAdapter` (`[Host]` prepare/launch logging, 20s prepare timeout, set-based player tracking ignoring `[Scripting]`, broadened error pattern tracking & sanitized exit reason detail, 1.5s graceful console drain on `stop()`); hardened `BedrockHostApplication` (`followSslRedirects(false)`), `DiagnosticsSanitizer` (`\b` word boundary), `AndroidLocalNetworkProvider` (`TRANSPORT_VPN` detection before Wi-Fi), `AndroidHistoricalExitReasonReader` (60s window), `DataStoreHostStateStore` (`IOException` recovery), `RuntimeProvisioner` (isolated Playit optional download from `installState`), `PlayitTunnelManager` (`8192`-char probe cap, 100-line `recentLogs`, post-startup exit watcher), `BdsVersionManager` (concurrent `async` catalog, `Accept-Encoding: identity`, pre-backup `bedrock_server` check, preserved dev packs & `valid_known_packs.json`, stock sub-pack merge, fresh-install port sync, symlink-safe cache wipe), and `ServerPropertiesStore` (blank-key guard); persisted self-check metadata in `HostStoreSnapshot` and overhauled Material 3 UI (`TerminalWell`, `WarningContainer`, `OnlineContainer`, `SnackbarSurface`, `RuntimeSetupFlow`, compact `RuntimeDiagnosticsSheet`, `DashboardScreen` live Metadata Strip + `RESUMED`-gated 3-line `MiniLiveOutputWell`, `VersionsScreen` Status card + Searchable Picker bottom sheet, `ConsoleAndPlayersScreen` compact toolbar + unified command bar + indexed keys, `ConfigScreen` grouped tonal properties container + filter, `NetworkScreen` `ON_RESUME` + Playit log well, `OsSurvivalScreen` live Battery/Notifications/PPK/Shizuku status checks via `OsSurvivalChecker` with zero checkboxes). **Verified 82/82 unit tests (0 skipped), `:app:lintDebug` 0 failure/warning fingerprints, `:app:assembleDebug` green.**
- [x] **M3.6.1 — `fix/m3.6.1-presets-oled-lscpu` (2 Safe Box64 Presets, Auto-Blackout OLED Desk Mode, Synthetic `lscpu` Topology & Console Error Marker Fix)**:
      Simplified `Box64Preset` to two safe profiles (`BALANCED` = `"Default"` fastest-safe with `BIGBLOCK=1`, `STRONGMEM=2`, `WEAKBARRIER=1`, `SAFEFLAGS=1`, `NATIVEFLAGS=1`, `FASTROUND=1`, `FASTNAN=1`, `DYNACACHE=1`; and `SAFE` = `"Safe"` fallback with `FORWARD=128`, `CALLRET=0`, `WEAKBARRIER=0`, `SAFEFLAGS=2`, `DYNACACHE=0`), removing `Box64Preset.FAST`, `requiresDataLossWarning`, `FastPresetWarningDialog`, and `"Risky"` pill; enabled `coerceInputValues = true` in `DataStoreHostStateStore.JSON` so legacy `"FAST"` snapshots coerce cleanly to `BALANCED`, updated `ConfigViewModel`/`ConfigScreen` for immediate preset switching and `DashboardScreen`/`DashboardViewModel` fallbacks to `Box64Preset.BALANCED.displayName`; redesigned `OledDeskHostScreen` with testable `OledDisplayController`/`OledDisplayState` (starts awake for 6s under `repeatOnLifecycle(RESUMED)` then `fadeOut(500ms)` to 100% pure `#000000` black with zero running timers while asleep, pocket-safe double-tap wake + burn-in shift increment, double-tap/1.2s-hold exit while awake, hold-pauses-blackout and Sustained Perf resets 6s timer, `BackHandler` wakes asleep HUD before 2s confirm-exit); exposed `fakeSysCpuDir` (`possible`, `online`, `present` written with `"0\n"` or `"0-${cores - 1}\n"` mode `0644`) in `ProotRuntimeEngine` and bind-mounted into `/sys/devices/system/cpu/*` for `lscpu`; replaced bare `"error"` in `BedrockVanillaAdapter.ERROR_LINE_PATTERNS` with explicit markers (`"[error]"`, `" error]"`, `"error:"`, `"error while loading"`, `"fatal:"`, `"crashreporter"`, `"sigabrt"`). **Verified 86/86 unit tests (0 skipped), `:app:lintDebug` 0 errors/0 failure or warning fingerprints, `:app:assembleDebug` green.**
- [x] **M4A — `feat/m4a-storage-backups-release` (Default Box64 Stability Fix, Write-Locked SAF Storage, Content Importer, BDS Hot Backups, In-App Files/Editor UI & R8 Release Build Verification)**:
      Stabilized `Box64Preset.BALANCED` (`"Default"`) to proven-safe BDS 1.26.70.3 DynaRec flags (`BIGBLOCK=0`, `FORWARD=128`, `CALLRET=0`, `STRONGMEM=2`, `SAFEFLAGS=2`, `WEAKBARRIER=1`, `NATIVEFLAGS=1`, `FASTROUND=1`, `FASTNAN=1`, `DYNACACHE=1`) and `Box64Preset.SAFE` (`"Safe"`) as strict fallback (`DYNACACHE=0`, `WEAKBARRIER=0`, `NATIVEFLAGS=0`, `FASTROUND=0`, `FASTNAN=0`); exposed `ServerManager.isServerActive(serverId)`; implemented pure-JVM `ServerPathGuard` (`android-security-guard` §2: canonical containment under `filesDir/servers/`, blocked `keys/`/`bedrock_server`/`.bedrockhost-*`, symlink rejection, live LevelDB write-lock on `worlds/*/db` & `worlds/*/db/*` + ancestor protection for `<runningServer>`, `worlds`, `worlds/<world>` while active) and registered write-locked SAF `ServerDocumentsProvider` (`${applicationId}.documents`, `MANAGE_DOCUMENTS`, dynamic `COLUMN_FLAGS` omission on locked entries); built pure-Kotlin `ContentPackImporter` (`android-security-guard` §1: `ArchiveExtractor.extractZip` staging for `.mcpack`, `.mcaddon` with nested `.mcpack` max depth 2 + multi-folder packs, `.mcworld` with `level.dat` & live-lock guard); built `WorldBackupManager` (cold backup + true BDS `save hold`/`save query`/`save resume` hot backup with exact manifest byte truncation, `NonCancellable` guaranteed `save resume`, non-db metadata inclusion, 5-backup retention pruning preserving `pre-upgrade-*.zip`, and stopped-only Zip Slip-safe restore); extended `ConfigSubSection` to `Properties` / `Files` / `Engine` and added `FilesViewModel` + `FilesScreen` (Quick Actions `OpenDocument` importer + `Create/Hot Backup` + SAF tip, breadcrumb file browser, `+ Folder`/`+ File`/`Rename`/`Delete`, edge-to-edge dark monospace code editor with `Save` and `Save & /reload`, backups list with confirmation-gated `Restore`/`Delete`) wired through `AppContainer` & `HostNavigation`; added `storage.**` serialization rules + targeted unused Commons Compress codec `-dontwarn` rules in `proguard-rules.pro`. **Verified 99/99 unit tests (0 skipped), `:app:lintDebug` 0 errors/warnings, `:app:assembleDebug` green, `:app:assembleRelease` (R8 `isMinifyEnabled = true`, `isShrinkResources = true`) green.**
- [ ] **M4B (Optional / Deferred) — Local Web Panel**: Hardened Ktor web panel (`android-security-guard` §4: opt-in LAN bind, `SecureRandom` PIN + PBKDF2/scrypt + constant-time verify, rate limiting, CSRF, `HttpOnly`/`SameSite=Strict` sessions, CSP).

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
│   ├── libs.versions.toml                   # Pinned AGP 8.13.2, Kotlin 2.3.21, Compose BOM 2026.05.01, lifecycle-viewmodel-compose, deps
│   └── wrapper/
└── app/
    ├── build.gradle.kts                     # arm64-v8a, minSdk 28 / targetSdk 28 / compileSdk 36, public-safe signing
    ├── proguard-rules.pro                   # kotlinx.serialization keeps (core.model, bds, data, network, storage) + targeted R8 rules
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml          # BedrockHostApplication, specialUse ServerForegroundService, ServerDocumentsProvider, signature receiver perm, network_security_config
        │   ├── res/
        │   │   ├── drawable/                # ic_launcher_foreground, ic_launcher_background, ic_stat_bedrock_host
        │   │   ├── values/                  # Soft Graphite dark theme, strings, notification/FGS/SAF labels
        │   │   └── xml/                     # network_security_config.xml (cleartext localhost/127.0.0.1 only)
        │   └── java/com/ishikawamodz/bedrockhost/
        │       ├── BedrockHostApplication.kt # Application + lazy AppContainer (zero startup launches)
        │       ├── bds/                     # BdsVersionModels, ServerPropertiesStore, BdsVersionManager, PlayerConfigStore
        │       ├── core/model/              # ServerType, Box64Preset, NetworkMode, ServerState, ServerInstance, RuntimeDiagnostics
        │       ├── core/theme/              # Soft Graphite & Cobalt M3 palette, Typography + tnum numeric styles
        │       ├── data/                    # ServerRepository (DataStore/InMemory, canonical server directories & settings)
        │       ├── network/                 # NetherNetConfigValidator, NetworkDiagnosticsManager, PlayitTunnelManager
        │       ├── runtime/                 # ArtifactManifest, ArchiveExtractor, PosixOps, RuntimeProvisioner, ProotRuntimeEngine, BedrockVanillaAdapter + interfaces
        │       ├── service/                 # StdinCommandSanitizer, ConsoleRingBuffer, CrashWatchdog, ServerManager, ServerForegroundService
        │       ├── storage/                 # ServerPathGuard, ServerDocumentsProvider, ContentPackImporter, WorldBackupManager
        │       ├── telemetry/               # DeviceTelemetryRepository, VisibilityGatedTelemetrySource
        │       └── ui/
        │           ├── MainActivity.kt      # Edge-to-edge activity (isNavigationBarContrastEnforced = false on API 29+)
        │           ├── components/          # BedrockIcons, CommonComponents (CopyAddressPill, CompactInlineBanner, StatusPill, SectionCard, ActionBanner, SystemSettingsHelper)
        │           ├── navigation/          # HostTab, HostViewModel, HostShellContent, HostRootScreen, ServerSwitcherSheet
        │           ├── dashboard/           # DashboardViewModel, DashboardScreen, HardwareTelemetryCard, RuntimeDiagnosticsSheet, RuntimeSetupFlow
        │           ├── oled/                # OledDeskHostScreen, OledDisplayController, OledBurnInShiftCalculator (6s auto-blackout)
        │           ├── console/             # ConsolePlayersViewModel, ConsoleAndPlayersScreen
        │           ├── versions/            # VersionsViewModel, VersionsScreen
        │           ├── config/              # ConfigViewModel, ConfigScreen (Properties / Files / Engine, Visual/Raw, VanillaSafeDiffSheet, Box64 Default/Safe presets)
        │           ├── files/               # FilesViewModel, FilesScreen (Pack/World Importer, File Browser, Code Editor + /reload, Backups)
        │           ├── network/             # NetworkViewModel, NetworkScreen
        │           └── settings/            # OsSurvivalChecker, OsSurvivalViewModel, OsSurvivalScreen
        └── test/java/com/ishikawamodz/bedrockhost/
            ├── bds/                         # BdsVersionManagerTest, ServerPropertiesStoreTest
            ├── core/                        # CoreModelsTest, ThemePaletteTest
            ├── data/                        # ServerRepositoryAndPlayersStoreTest
            ├── network/                     # NetherNetAndDiagnosticsTest, PlayitTunnelManagerTest
            ├── runtime/                     # JvmPosixOps, ArtifactManifestTest, RuntimeProvisionerAndArchiveTest, Box64AndProotEngineTest
            ├── service/                     # StdinCommandSanitizerTest, ConsoleRingBufferTest, CrashWatchdogAndServerManagerTest
            ├── storage/                     # ServerPathGuardTest, ContentPackImporterTest, WorldBackupManagerTest
            ├── telemetry/                   # VisibilityGatedTelemetryTest
            └── ui/
                ├── config/                  # ConfigAndPresetGateTest
                ├── dashboard/               # DashboardFormattingTest
                ├── files/                   # FilesViewModelTest
                ├── oled/                    # OledBurnInShiftTest
                ├── settings/                # OsSurvivalCheckerTest
                └── versions/                # VersionsViewModelTest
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

## Handoff Notes for Milestone 4B (Optional / Deferred)

1. **Local Ktor Web Panel (`android-security-guard` §4):**
   - Strictly opt-in (default off), bound to LAN interface only (never `0.0.0.0` without PIN).
   - PIN ≥ 6 digits via `SecureRandom`, salted PBKDF2/scrypt hash verified with `MessageDigest.isEqual`, per-IP exponential backoff + lockout ≥ 60s, `HttpOnly`/`SameSite=Strict` random 256-bit sessions, CSRF token + `Origin`/`Host` validation on POST routes, CSP/nosniff/DENY headers, HTML-escaped log rendering.
   - Reuse `StdinCommandSanitizer` for console routes and `ServerPathGuard` for all file routes; never expose a generic shell exec endpoint.
2. **Locked Invariants Preserved Across M1–M4A:**
   - `VisibilityGatedTelemetrySource` + `HardwareTelemetryCard` (`SharingStarted.WhileSubscribed(0, 0)` + `Lifecycle.State.RESUMED`) MUST remain strictly scoped to the visible telemetry card (never collected in `Application`, `MainActivity`, root nav host, `ServerForegroundService`, or `OledDeskHostScreen`).
   - All text-input screens inside `HostShellContent`'s `Scaffold` use `consumeWindowInsets(contentPadding)` + `androidx.compose.foundation.layout.fitInside(androidx.compose.ui.layout.WindowInsetsRulers.Ime.current)`, full-screen dialogs use `decorFitsSystemWindows = false` + `safeDrawingPadding()`, and `MainActivity` sets `window.isNavigationBarContrastEnforced = false` on SDK 29+.
   - Remember `targetSdk` stays locked at `28` forever (`GEMINI.md`).

## Notes

- `targetSdk` stays at 28 forever (W^X exec of rootfs libraries). See `GEMINI.md`.
- `.so` binaries, BDS zips, rootfs tarballs, `runtime-cache/`, worlds/packs, and all keystores (`*.keystore`, `*.jks`, `keystore.properties`, `signing/`) are git-ignored (public-repo safe).
- Direct `repo1.maven.org` requests from this VM can hit HTTP 429; Gradle build scripts include Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) before `mavenCentral()`.
