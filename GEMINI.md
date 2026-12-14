# Bedrock Host Android — Agent Rules

Single-source-of-truth engineering rules (`CLAUDE.md` delegates here). Read `PROGRESS.md` first on every fresh chat. Skills live in `.agents/skills/` (symlinked in `.claude/skills/`).

## Architecture
- Single-process Kotlin + Jetpack Compose (Material 3) host for official **Minecraft: Bedrock Dedicated Server (BDS)** behind clean `ServerEngineAdapter`, `RuntimeProvider`, and `RuntimeEngine` interfaces (ready for future JVM engines or zero-PRoot backends without rewriting the app).
- Instant Friend Invites & QR codes are **removed** (Copy Address pill only; zero QR/ZXing deps). Ktor Web Panel (M4B) is **optional/deferred**.
- UI theme "Soft Graphite & Cobalt": surfaces `#0d0f14` / `#13161d` / `#191d26` / `#252a37`, accent Cobalt `#4f6ef7`, primary text `#e6e9ef`; numeric readouts in monospace with `tabular-nums` (`fontFeatureSettings = "tnum"`). Zero WebView, zero image loaders.
- Hardware telemetry (read-only battery %, battery temp, RAM, storage): strictly **read-only** (NEVER auto-shutdown or throttle on temperature) and MUST pause completely when unseen (`SharingStarted.WhileSubscribed(0)` + `collectAsStateWithLifecycle(Lifecycle.State.RESUMED)` inside the exact visible card).

## Build, SDK & Signing Pins
- Gradle `8.13`, AGP `8.13.2` (`buildToolsVersion = "35.0.0"`), Kotlin `2.3.21` (`org.jetbrains.kotlin.plugin.compose` + `org.jetbrains.kotlin.plugin.serialization`), `androidx.compose:compose-bom:2026.05.01` (do NOT pull `2026.08.00+`).
- `minSdk = 28`, `compileSdk = 36`, `targetSdk = 28`, `arm64-v8a` only.
- **NEVER bump `targetSdk` above 28.** Sideloaded W^X execution of extracted ARM64 rootfs libraries requires it. Keep `lint { disable += "ExpiredTargetSdkVersion" }`.
- `packaging { jniLibs { useLegacyPackaging = true } }` — do NOT duplicate `android:extractNativeLibs` in `AndroidManifest.xml`.
- Public-repo signing only: NEVER commit `.keystore`/`.jks`/`keystore.properties` files. Sign via env vars (`KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`) or gitignored `keystore.properties`, falling back to standard Android debug signing for forks. Maintain `LICENSE` (MIT) and `THIRD_PARTY_NOTICES.md`.

## Binary ABI & Runtime Rules
- `app/src/main/jniLibs/arm64-v8a/` holds **ONLY** Android Bionic binaries (`libproot.so`, `libproot_loader.so`) executed from `applicationInfo.nativeLibraryDir` strictly as child processes via `ProcessBuilder`.
- `libproot.so` + `libproot_loader.so`: zero `/data/data/com.termux` RPATH/RUNPATH/NEEDED, zero `libtalloc.so`/`libandroid-shmem.so` NEEDED (`readelf -d`), 16 KB ELF alignment (`Align 0x4000` via `readelf -l`).
- `box64` (`v0.4.4`) is baked into `/usr/local/bin/box64` inside the CI-built Ubuntu 24.04 ARM64 rootfs tarball (`ubuntu-24.04-bds-rootfs-arm64.tar.gz`) along with x86_64 `libstdc++.so.6` + `libgcc_s.so.1` in `/usr/lib/box64-x86_64-linux-gnu/`, `libcurl4t64`, `libssl3t64`, `zlib1g`, `libbsd0`, `ca-certificates`, plain `/etc/resolv.conf`, and `tar --hard-dereference`.
- `playitd-linux-aarch64` (`v2.1.0`, static ARM64 ELF) is downloaded on demand when Playit networking is used.
- Every PRoot launch sets `PROOT_NO_SECCOMP=1`, `PROOT_TMP_DIR`, `PROOT_LOADER`, and `LD_LIBRARY_PATH=.`.

## Platform, Networking & Security
- `ServerForegroundService`: `specialUse` FGS with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`; guard the API 34+ `startForeground(id, notif, FOREGROUND_SERVICE_TYPE_SPECIAL_USE)` overload by `SDK_INT`.
- OLED Desk Host Mode: true-black, dimmed, burn-in-safe status screen while hosting.
- NetherNet: `transport=nethernet`; TCP `server-port` serves `/v1/join`; `server-udp-ports` matches Playit's assigned UDP range 1:1 on the phone's LAN IP.
- BDS upgrades preserve `keys/`, `worlds/`, `server.properties`, and allowlist/permissions configs.
- `ServerDocumentsProvider`: exposes `filesDir/servers/` only (canonical containment) and enforces a live LevelDB write-lock on `<runningServer>/worlds/*/db/*` while BDS is running.
- Archive extraction uses pure-Kotlin Apache Commons Compress (never shell out to `/system/bin/tar`). Follow `android-security-guard` for Tar/Zip Slip, DocumentsProvider, stdin sanitization, SHA-256 verification, and optional Ktor panel hardening.

## Efficiency & Verification Rules
- Run ALL Gradle commands exclusively through `.agents/skills/gradle-run/scripts/gradle_run.py` (`create` -> `run` -> `finish`); never run raw `gradle`/`./gradlew` or pipe Gradle output.
- Zero placeholders, zero `TODO` stubs, zero skipped tests. Never commit binaries, rootfs tarballs, BDS zips, worlds/packs, or keystores.
- Work on a branch per milestone; commit as `ishikawamodz`; update `PROGRESS.md` at the end of every milestone.
- Milestone gate: `:app:testDebugUnitTest`, `:app:lintDebug`, and `:app:assembleDebug` must all pass via `gradle_run.py`.
