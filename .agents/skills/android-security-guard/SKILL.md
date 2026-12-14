---
name: android-security-guard
description: Security checklist for the Bedrock host app. Use when writing or reviewing code that extracts archives (.zip, .mcpack, .mcaddon, .mcworld, rootfs .tar.gz), serves files via ServerDocumentsProvider, forwards text to the BDS stdin console, exposes the local Ktor web panel, or downloads/installs proot, box64, playit-cli, or the ARM64 rootfs. Don't use for generic Compose UI or Gradle work.
---

# Android security guard

Apply every relevant section before merging. Each rule has a required unit test.
Never weaken a check to make a test pass; fix the input or the caller instead.

## 1. Zip Slip / Tar Slip (all archive extraction)

Applies to `.zip`, `.mcpack`, `.mcaddon`, `.mcworld`, BDS `bedrock-server-*.zip`, and rootfs `.tar.gz`.

- Resolve every entry against the canonical destination and reject anything outside it:

  ```kotlin
  fun safeResolve(destDir: File, entryName: String): File {
      require(!entryName.contains('\u0000')) { "NUL in entry name" }
      val root = destDir.canonicalFile
      val out = File(root, entryName).canonicalFile
      require(out.toPath().startsWith(root.toPath()) && out != root) { "Path escape: $entryName" }
      return out
  }
  ```
- Reject absolute names (`/…`, `C:\…`), `..` segments, and backslash-separated names before resolving.
- Tar: allow only regular files, directories, and symlinks whose **resolved target** stays inside the root
  (resolve relative to the link's parent). For Ubuntu rootfs archives, absolute symlink targets
  (e.g. `/lib/aarch64-linux-gnu/...`) are allowed **ONLY** when virtually resolved inside `rootfs`
  (PRoot `-r <rootfs>` semantics: resolve leading `/` relative to `rootfs`, reject any `..` traversal
  escaping `rootfs`; reject absolute symlinks for non-rootfs archives).
- **Forbid `Files.createLink()` hardlinks** on Android SELinux — copy the resolved target file bytes
  instead (and build rootfs tarballs with `tar --hard-dereference`).
- Skip device nodes, FIFOs, and sockets. Never follow a symlink created earlier in the same archive
  when writing a later entry (check `Files.isSymbolicLink` on every parent; use `LinkOption.NOFOLLOW_LINKS`).
- Never preserve setuid/setgid bits; mask modes with `0o755` / `0o644`.
- Cap total uncompressed bytes, entry count, and per-entry size (zip-bomb guard). Fail closed.
- Extract into a temp sibling dir, then atomically rename into place; delete the temp dir on failure.
- Tests: `../evil`, `/etc/passwd`, `a/../../x`, `a\..\x`, symlink `-> /data` (rejected for non-rootfs),
  virtual rootfs absolute symlink allowlist vs escape (`-> /../../etc/passwd`), symlink-then-file chain,
  hardlink copy/rejection, oversized entry.

## 2. ServerDocumentsProvider containment

- Root is `context.filesDir.resolve("servers").canonicalFile`. Every document ID maps to a path that
  is canonicalized and checked with `startsWith(root)` **on every call** (`queryChildDocuments`,
  `openDocument`, `createDocument`, `renameDocument`, `deleteDocument`, `moveDocument`, `copyDocument`).
- Treat document IDs as untrusted input: reject `..`, NUL, and absolute paths; never concatenate strings.
- `renameDocument` / `createDocument` display names: reject `/`, `\`, NUL, `.`, `..`; enforce length ≤ 255.
- Never expose `rootfs/`, `runtime/`, binaries, `keys/` secrets, or the panel PIN store through the provider.
- Enforce a **live LevelDB write-lock** on `<runningServer>/worlds/*/db/*` while BDS is running:
  reject write, truncate, rename, delete, and move mutations on active LevelDB database files to prevent corruption.
- Re-check containment after creating or renaming files, because a symlink inside the tree may point outside.
- Tests: ID `servers/../shared_prefs`, symlink inside `servers/` pointing outside, rename to `../x`,
  mutating `<runningServer>/worlds/<world>/db/CURRENT` while BDS is running -> rejected.

## 3. BDS stdin command sanitization

- A console command is exactly one line. Reject (do not strip silently) any char where
  `c == '\n' || c == '\r' || c.isISOControl()` and Unicode line/paragraph separators `\u2028` / `\u2029`.
- Trim, enforce max length (e.g. 512 chars), then write `command + "\n"` with UTF-8 and flush.
- Same validator for every source: Compose console, Ktor panel, quick-action buttons, scheduled tasks.
- Player names / args inserted into templated commands must match `^[A-Za-z0-9 _-]{1,32}$` or be quoted per BDS rules.
- Tests: `say hi\nstop`, `\r`, `\u0000`, `\u001b[2J`, `\u2028`, 10 KB payload.

## 4. Local Ktor web panel hardening

- Bind to the LAN interface only when the user enables the panel; default off. Never bind on `0.0.0.0` with no PIN.
- PIN: ≥ 6 digits, generated with `SecureRandom`, stored as a salted hash (PBKDF2/scrypt), compared with
  `MessageDigest.isEqual` (constant time). Never log the PIN or session tokens.
- Rate limit by client IP: e.g. 5 failures → exponential backoff, lockout ≥ 60 s; also a global cap.
- Every route except `/login` requires an authenticated session (`HttpOnly`, `SameSite=Strict`, random 256-bit token, idle expiry).
- State-changing routes are POST only, require a CSRF token, and check `Origin`/`Host`.
- Console input goes through section 3; file routes go through section 2's containment helper.
  No route executes shell commands or arbitrary paths; there is no generic "exec" endpoint.
- Set `Content-Security-Policy`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`; escape all log output rendered as HTML.
- Tests: unauthenticated access to each route → 401, brute force → lockout, `../` in file params → 400.

## 5. SHA-256 verification of downloaded artifacts

- Applies to Android Bionic `libproot.so` + `libproot_loader.so` (`jniLibs/arm64-v8a/`),
  CI-built Ubuntu 24.04 ARM64 rootfs tarball (`ubuntu-24.04-bds-rootfs-arm64.tar.gz` containing
  rootfs-baked `/usr/local/bin/box64`), optional on-demand static `playitd-linux-aarch64`, and
  official BDS `bedrock-server-*.zip` archives.
- Pin expected digests in source (a versioned `ArtifactManifest`), never fetch the digest from the same host as the file.
- Download over HTTPS to a temp file, stream through `MessageDigest.getInstance("SHA-256")`,
  compare hex lowercase with constant-time equality, then atomically move into place and `setExecutable(true, true)`.
- On mismatch: delete the temp file, surface an error, never execute or extract it, never fall back to an unverified copy.
- Re-verify bundled `jniLibs` binaries at first run only if they are copied out of `nativeLibraryDir`.
- Tests: tampered byte → rejected and deleted, truncated download → rejected, correct file → installed.

## Review checklist

- [ ] Archive extraction uses the shared `safeResolve` + link/size guards (section 1)
- [ ] DocumentsProvider canonical containment on every entry point (section 2)
- [ ] All stdin writes go through one validator (section 3)
- [ ] Panel: constant-time PIN, rate limit, auth on every route, no RCE/path escape (section 4)
- [ ] All downloaded executables/rootfs pinned and SHA-256 verified before use (section 5)
- [ ] Negative unit tests exist for each rule touched
