# Bedrock Host Android — Agent Rules

Native Android app that self-hosts Minecraft: Bedrock Dedicated Server (BDS) on-device using bundled
ARM64 `proot` + `box64` + `playit-cli` and a minimal ARM64 Ubuntu 24.04 glibc rootfs.
Read `PROGRESS.md` first on every fresh chat. Skills live in `.agents/skills/` (mirrored in `.claude/skills/`).

## Architecture
- Kotlin + Jetpack Compose, Material 3, single `app` module, `arm64-v8a` only.
- Theme "Soft Graphite": surfaces `#0d0f14` / `#13161d` / `#191d26` / `#252a37`, accent Cobalt `#4f6ef7`,
  primary text `#e6e9ef`; numeric readouts in monospace with `tabular-nums` (`FontFeatureSettings "tnum"`).
- `minSdk = 28`, `compileSdk = 36` (AGP `8.9.0+`), `targetSdk = 28`.
- **NEVER bump `targetSdk` above 28.** It is intentional: sideloaded W^X execution of downloaded ARM64
  rootfs libraries requires it. Keep `lint { disable += "ExpiredTargetSdkVersion" }` in Gradle.
- Binaries ship as `jniLibs/arm64-v8a/lib*.so` with `packaging { jniLibs { useLegacyPackaging = true } }`
  and are executed from `applicationInfo.nativeLibraryDir`.

## Binary ABI rules
- `libproot.so` + `libproot_loader.so`: Android **Bionic** executables. Zero `/data/data/com.termux` RPATHs
  (verify with `readelf -d`).
- `libbox64.so` + `libplayit.so`: ARM64 **glibc** executables, bind-mounted and run *inside* the Ubuntu 24.04
  ARM64 proot rootfs (exception: `playit-cli` built static musl may run directly).
- Rootfs must contain `libcurl4t64`, `libssl3t64`, `ca-certificates`, and a valid `/etc/resolv.conf`.
- Every proot launch sets `PROOT_NO_SECCOMP=1`, `PROOT_TMP_DIR`, `PROOT_LOADER`, and `LD_LIBRARY_PATH=.`.

## Platform & networking rules
- `ServerForegroundService`: `specialUse` FGS with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`; guard the
  API 34+ `startForeground(id, notif, FOREGROUND_SERVICE_TYPE_SPECIAL_USE)` overload by `SDK_INT`.
- OLED Desk Host Mode: true-black, dimmed, burn-in-safe status screen while hosting.
- NetherNet: `transport=nethernet`; TCP `server-port` serves `/v1/join`; `server-udp-ports` must match
  Playit's assigned UDP range 1:1 and bind on the phone's LAN IP.
- BDS upgrades preserve `keys/` alongside `worlds/`, `server.properties`, allowlist/permissions configs.
- `ServerDocumentsProvider` exposes `filesDir/servers/` only (canonical containment, never escape).
- Debug builds sign with the tracked deterministic `signing/dev-debug.keystore` so CI APKs upgrade in place.
- Battery/thermal: strictly **read-only** display. NEVER auto-shutdown or throttle on temperature.

## Security
Use the `android-security-guard` skill for archive extraction, DocumentsProvider, stdin, Ktor panel, and
downloads (Zip/Tar Slip, canonical paths, newline injection, constant-time PIN + rate limit, SHA-256 pins).

## Efficiency rules
- Read `PROGRESS.md` first; use targeted `rg` searches instead of full tree dumps.
- Cap Gradle output: `./gradlew <task> --console=plain 2>&1 | tail -n 80` (or the `gradle-run` skill wrapper).
- Never commit `.so` binaries, BDS `.zip` files, rootfs tarballs, worlds/packs, or release keystores.
- Update `PROGRESS.md` (checklist + directory map) at the end of every milestone.
- Work on a branch per milestone; commit as `ishikawamodz`.

## Verification
```sh
./gradlew testDebugUnitTest --console=plain 2>&1 | tail -n 80
./gradlew assembleDebug --console=plain 2>&1 | tail -n 80
```
Both must pass before a milestone is marked done.
