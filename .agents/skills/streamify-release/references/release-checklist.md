# Streamify Release Pre-Flight Checklist

Use this checklist before and after publishing any release tag (`vX.Y.Z` or `vX.Y.Z-beta`).

---

## 1. Pre-Flight Code & Hygiene Checks

- [ ] **Clean Working Tree**: `git status` returns clean working tree on `main`.
- [ ] **Submodules Synchronized**: `git submodule status` shows no modified files or detached unintended SHAs.
- [ ] **No Emoji Check**: Git log, commit messages, PR titles, and `CHANGELOG.md` contain 0 Unicode emojis.
- [ ] **Version Alignment**:
  - `gradle/libs.versions.toml`: `version-name` and `version-code` bumped.
  - `desktopApp/build.gradle.kts`: matches target version.
  - `conveyor.conf`: verified.
- [ ] **Engine Tests**: `cargo nextest run --workspace` passes cleanly.

---

## 2. Release Tagging & Dispatch

- [ ] **Annotated Git Tag**: `git tag -a vX.Y.Z -m "release: vX.Y.Z"` created.
- [ ] **Tag Pushed**: `git push origin vX.Y.Z` dispatched.
- [ ] **CI Pipeline Monitored**: GitHub Actions `Release` workflow completes with all green checks:
  - [ ] Rust Core Nextest Matrix
  - [ ] Android APK Packaging (Universal + Split ABIs)
  - [ ] Desktop Packaging (macOS DMG, Windows MSI, Linux DEB/AppImage)
  - [ ] iOS Framework & Bundle Packaging
  - [ ] Web WASM Packaging
  - [ ] Publish Release (`SHA256SUMS` + `version.json`)

---

## 3. Post-Publish Verification

- [ ] **Release Artifacts Attached**:
  - `Streamify-v<tag>.apk`
  - `Streamify-v<tag>-arm64-v8a-release.apk`
  - `Streamify-v<tag>-armeabi-v7a-release.apk`
  - `Streamify-v<tag>-x86_64-release.apk`
  - `Streamify-<version>.dmg`
  - `Streamify-<version>.msi`
  - `streamify_<version>_amd64.deb`
  - `Streamify-<version>-x86_64.AppImage`
  - `Streamify-v<tag>-ios-arm64.zip`
  - `Streamify-v<tag>-web-wasm.zip`
  - `SHA256SUMS`
  - `version.json`
- [ ] **Manifest Integrity Check**: `version.json` verified with all SHA256 checksums matching `SHA256SUMS`.
- [ ] **CDN Cache Check**: Client-side fetch of `version.json` succeeds without 404 or cache stagnation.
- [ ] **In-App Prompt Smoke Test**: Verified update prompt appears on existing client with accurate architecture tag.
