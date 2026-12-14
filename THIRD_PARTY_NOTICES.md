# Third-Party Notices

This repository contains MIT-licensed Android application source code (`LICENSE`) and CI build recipes that assemble or download runtime helper components for hosting Minecraft: Bedrock Dedicated Server (BDS) on ARM64 Android devices.

## 1. PRoot (`libproot.so`, `libproot_loader.so`)
- **Upstream PRoot:** `termux/proot` (`v5.1.107.105`, commit `313522956f1b189a231ae26e06b345c323eb8f44`) — **GPL-2.0-or-later** (`https://github.com/termux/proot`).
- **Static Allocator Library:** Samba `talloc` `2.5.0` — **LGPL-3.0-or-later** (`https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz`).
- **Combined Effective License of `libproot.so`:** **GPL-3.0-or-later** (resulting from statically linking GPL-2.0-or-later PRoot with LGPL-3.0-or-later `talloc`).
- **Process Boundary:** The Android application does **not** link against `libproot.so` or `libproot_loader.so` via JNI or shared library loading. `libproot.so` and `libproot_loader.so` are packaged into `jniLibs/arm64-v8a/` solely so Android extracts them into an executable `nativeLibraryDir`, and `libproot.so` is launched strictly as an independent child OS process via `java.lang.ProcessBuilder`.
- **Source & Build Recipe:** Complete build instructions and patches live in `.github/workflows/build-runtime-assets.yml`.

## 2. Box64 (`box64` + x86_64 runtime support libraries)
- **Upstream Box64:** `ptitSeb/box64` (`v0.4.4`) — **MIT License** (`https://github.com/ptitSeb/box64`).
- **Bundled x86_64 C++ / GCC runtime libraries (`libstdc++.so.6`, `libgcc_s.so.1`):** Extracted from `box64-bundle-x86-libs-v0.4.4.tar.gz` (`ptitSeb/box64` `v0.4.4` release) and placed in `/usr/lib/box64-x86_64-linux-gnu/` inside the rootfs — **GPL-3.0-with-GCC-exception** (GCC Runtime Library Exception).

## 3. Playit Agent (`playitd-linux-aarch64`)
- **Upstream Project:** `playit-cloud/playit-agent` (`v2.1.0`, static `playitd` from `playit_arm64.deb`) — **BSD-2-Clause License** (`https://github.com/playit-cloud/playit-agent`).
- Downloaded on demand at runtime only when Playit tunneling is enabled.

## 4. Ubuntu 24.04 ARM64 Minimal Rootfs Packages
- Base image: `ubuntu:24.04` (`linux/arm64`) with `libcurl4t64`, `libssl3t64`, `zlib1g`, `libbsd0`, and `ca-certificates`.
- Full upstream Debian/Ubuntu package copyright notices are preserved verbatim inside the rootfs archive under `/usr/share/doc/*/copyright`.

## 5. Minecraft: Bedrock Dedicated Server (BDS)
- Proprietary software owned by Mojang AB / Microsoft Corporation.
- **Never redistributed** by this repository or its release assets. Users download official BDS archives directly at runtime subject to the Minecraft End User License Agreement (EULA).
