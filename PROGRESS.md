# PROGRESS

Read this first on every fresh chat. Update the checklist, directory map, and notes at the end of every milestone.

## Milestones

- [x] **M0 — `chore/env-setup`**: branch + git identity, lean Android skills (`.agents/skills/` ↔ `.claude/skills/`),
      `CLAUDE.md`/`GEMINI.md`, ignore files, this tracker, build-environment probe.
- [ ] **M1 — Project scaffold**: Gradle wrapper (AGP 8.9.0+, Kotlin, Compose BOM), single `app` module,
      `minSdk 28` / `compileSdk 36` / `targetSdk 28`, `arm64-v8a`, `useLegacyPackaging`, lint `ExpiredTargetSdkVersion` off,
      Soft Graphite + Cobalt M3 theme, `signing/dev-debug.keystore`, CI running unit tests + `assembleDebug`.
- [ ] **M2 — Runtime layer**: `ArtifactManifest` with pinned SHA-256, verified installer for `proot`/`box64`/`playit-cli`
      `jniLibs` + Ubuntu 24.04 ARM64 rootfs (Tar Slip–safe extraction, `libcurl4t64`, `libssl3t64`, `ca-certificates`,
      `/etc/resolv.conf`), proot launcher env (`PROOT_NO_SECCOMP`, `PROOT_TMP_DIR`, `PROOT_LOADER`, `LD_LIBRARY_PATH=.`).
- [ ] **M3 — BDS lifecycle**: BDS zip download/verify/extract (Zip Slip–safe), upgrade preserving `worlds/`, `keys/`, configs;
      `ServerForegroundService` (specialUse + API 34 guard), box64 process supervision, sanitized stdin console, log stream.
- [ ] **M4 — Networking**: `playit-cli` inside rootfs, NetherNet `transport=nethernet`, TCP `server-port` `/v1/join`,
      `server-udp-ports` matched 1:1 to Playit UDP range on the LAN IP, connection info UI.
- [ ] **M5 — Management & polish**: `ServerDocumentsProvider` (canonical containment), pack/world import, hardened Ktor
      web panel (constant-time PIN, rate limit), OLED Desk Host Mode, read-only battery/thermal display, release prep.

## Directory map

```
.
├── .agents/skills/        # 8 skills (source of truth) + README.md provenance
├── .claude/skills/        # relative symlinks → .agents/skills/*
├── CLAUDE.md / GEMINI.md  # identical agent rules
├── PROGRESS.md            # this file
├── .gitignore  .claudeignore  .geminiignore
└── app/                   # (M1) not yet created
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

## Notes

- `targetSdk` stays at 28 forever (W^X exec of rootfs libraries). See `CLAUDE.md`.
- `.so` binaries, BDS zips, rootfs tarballs, worlds/packs, and release keys are git-ignored; only
  `signing/dev-debug.keystore` is tracked.
