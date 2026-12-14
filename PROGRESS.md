# PROGRESS

Read this first on every fresh chat. Update the checklist, directory map, and notes at the end of every milestone.

## Milestones

- [x] **M0 — `chore/env-setup`**: branch + git identity, lean Android skills (`.agents/skills/` ↔ `.claude/skills/`),
      `CLAUDE.md`/`GEMINI.md`, ignore files, this tracker, build-environment probe.
- [x] **M1 (Prompt 1B-1) — `feat/m1-scaffold-ci`**: repo hygiene sync, Gradle `8.13` wrapper + AGP `8.13.2` / Kotlin `2.3.21` / Compose BOM `2026.05.01` scaffold, `minSdk 28` / `compileSdk 36` / `targetSdk 28`, `arm64-v8a`, `useLegacyPackaging`, `ExpiredTargetSdkVersion` lint off, public-safe signing, Soft Graphite & Cobalt M3 theme + `tnum` typography, `core/model/`, `runtime/` interfaces (`RuntimeEngine`, `RuntimeProvider`, `ServerEngineAdapter`), edge-to-edge `MainActivity`, unit tests, and GitHub Actions (`build-runtime-assets.yml` + `android-ci.yml`).
- [ ] **M2 (Prompt 1B-2) — Runtime layer**: `ArtifactManifest` with pinned SHA-256, verified installer for Bionic `libproot.so`/`libproot_loader.so`, Ubuntu 24.04 ARM64 rootfs (pure-Kotlin Apache Commons Compress Tar Slip–safe extraction with PRoot virtual rootfs symlinks & byte-copied hardlinks), on-demand `playitd-linux-aarch64`, concrete `RuntimeEngine` / `RuntimeProvider` (`PROOT_NO_SECCOMP=1`, `PROOT_TMP_DIR`, `PROOT_LOADER`, `LD_LIBRARY_PATH=.`).
- [ ] **M3 — BDS lifecycle**: BDS zip download/verify/extract (Zip Slip–safe), upgrade preserving `keys/`, `worlds/`, `server.properties`, allowlist/permissions configs; `ServerForegroundService` (`specialUse` + API 34 guard), `ServerEngineAdapter` for BDS + Box64 supervision, sanitized stdin console, log stream, Copy Address pill.
- [ ] **M4 — Networking (M4B optional/deferred)**: `playitd-linux-aarch64` tunneling, NetherNet `transport=nethernet`, TCP `server-port` `/v1/join`, `server-udp-ports` matched 1:1 to Playit UDP range on LAN IP; optional/deferred hardened Ktor web panel (M4B).
- [ ] **M5 — Management & polish**: `ServerDocumentsProvider` (canonical containment + live LevelDB write-lock on `<runningServer>/worlds/*/db/*`), pack/world import, OLED Desk Host Mode, strictly read-only lifecycle-gated hardware telemetry (`SharingStarted.WhileSubscribed(0)` + `RESUMED`), release prep.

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
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── res/                         # Soft Graphite dark theme, strings, adaptive monochrome launcher icon
        │   └── java/com/ishikawamodz/bedrockhost/
        │       ├── core/model/              # ServerType, Box64Preset, NetworkMode, ServerState, ServerInstance, RuntimeDiagnostics
        │       ├── core/theme/              # Soft Graphite & Cobalt M3 palette, Typography + tnum numeric styles
        │       ├── runtime/                 # RuntimeEngine, RuntimeProvider, ServerEngineAdapter interfaces
        │       └── ui/                      # Edge-to-edge MainActivity & HostScaffoldShell
        └── test/java/com/ishikawamodz/bedrockhost/
            └── core/                        # CoreModelsTest & ThemePaletteTest (10/10 green)
```

## Build environment probe (M0, 2026-12-12, cloud VM x86_64)

| Tool | Result |
|---|---|
| `java -version` | OpenJDK 21.0.13 (`JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`) |
| `gradle` | `/usr/share/gradle/bin/gradle` — Gradle 8.8 (too old for AGP 8.9; use the wrapper ≥ 8.11.1 from M1) |
| `android` | not found (no `android skills add`; android/skills were shallow-cloned instead) |
| `sdkmanager` | `/opt/android-sdk/cmdline-tools/latest/bin/sdkmanager` |
| `adb` | `/opt/android-sdk/platform-tools/adb` (1.0.41) |
| `curl` / `unzip` / `sha256sum` / `readelf` | present (curl 8.5.0, UnZip 6.00, GNU readelf 2.42) |
| `patchelf` | **not found** (`sudo apt-get install patchelf` if RPATH fixes are needed) |
| `$ANDROID_HOME` | `/opt/android-sdk` |
| `$ANDROID_SDK_ROOT` | unset |
| SDK platforms | `android-34`, `android-35`, `android-36` |
| SDK build-tools | `33.0.2`, `34.0.0`, `35.0.0` |
| NDK | not installed (not needed: prebuilt binaries) |

## Next Steps (Push & Trigger Native Runtime Asset CI)

1. Push the milestone branch and verify `Android CI` passes on GitHub:
   ```sh
   git push -u origin feat/m1-scaffold-ci
   ```
2. Trigger `build-runtime-assets.yml` (either directly from the branch, or after merging PR to `main` / pushing tag `runtime-assets-v1`):
   ```sh
   gh workflow run build-runtime-assets.yml --ref feat/m1-scaffold-ci
   ```
3. Confirm GitHub Release `runtime-assets-v1` publishes all 6 assets before starting **M2 (Prompt 1B-2)** so SHA-256 digests and sizes can be pinned into `ArtifactManifest`:
   - `libproot.so`
   - `libproot_loader.so`
   - `ubuntu-24.04-bds-rootfs-arm64.tar.gz`
   - `playitd-linux-aarch64`
   - `SHA256SUMS`
   - `runtime-manifest.json`

## Notes

- `targetSdk` stays at 28 forever (W^X exec of rootfs libraries). See `GEMINI.md`.
- `.so` binaries, BDS zips, rootfs tarballs, `runtime-cache/`, worlds/packs, and all keystores (`*.keystore`, `*.jks`, `keystore.properties`, `signing/`) are git-ignored (public-repo safe).
- Direct `repo1.maven.org` requests from this VM can hit HTTP 429; Gradle build scripts include Google's Maven Central mirror (`https://maven-central.storage-download.googleapis.com/maven2/`) before `mavenCentral()`.
