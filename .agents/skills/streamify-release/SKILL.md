---
name: streamify-release
description: Comprehensive release orchestration guide, checklist, and verification protocols for Streamify. Covers pre-flight checks, zero-emoji policy, Conventional Commits changelog generation, cross-platform artifact matrix validation (Android, iOS, Desktop macOS/Windows/Linux, Web WASM), versioning hygiene, CDN version.json synchronization, and emergency rollback procedures.
---

# Streamify Release Engineering Skill

Comprehensive guide, operational checklist, and deterministic verification protocols for releasing Streamify across all supported operating systems and architectures.

---

## 1. Core Principles & Non-Negotiable Standards

1. **Strict Zero-Emoji Policy**:
   - Streamify adheres to a zero-emoji policy across all release assets: Git tags, release titles, GitHub Release descriptions, in-app changelogs, commit messages, and PR headers.
   - Any emoji (Unicode pictographs, smileys, symbols) cheapens developer software and is strictly rejected during release linting.
2. **Honest Engineering Precision (Zero Fake Hype)**:
   - Never fabricate marketing hooks (e.g. "40% faster engine" or "revolutionary redesign").
   - If a release is a routine dependency bump or bugfix, state it plainly. Audiophiles and power users trust transparent runtime telemetry over marketing puffery.
3. **Atomic Multiplatform Parity**:
   - Never release a tag with partial platform coverage.
   - Every official release (`vX.Y.Z` or `vX.Y.Z-beta`) must build and verify all 5 platform targets: Android (universal + split ABIs), Desktop macOS (Universal), Desktop Windows (MSI x64), Desktop Linux (DEB + AppImage x64), and iOS (arm64).
4. **Zero-Lockout Guarantee**:
   - The app must never brick or lock out an offline user listening to cached local tracks.
   - Remote deprecation gates (`minSupportedVersionCode`) evaluate strictly when a valid CDN manifest is parsed over an active connection.

---

## 2. Pre-Flight Verification Checklist

Before creating a release tag, verify each item in this checklist:

### A. Repository & Submodule State
```bash
# 1. Ensure working directory is clean on main
git checkout main
git pull origin main
git status

# 2. Verify submodules are strictly up-to-date and unmodified
git submodule update --init --recursive
git submodule status
```
*Never create a release with dirty submodule worktrees or detached heads unless explicitly intended.*

### B. Version Synchronization
Synchronize version identifiers across all build configuration files:
- **`gradle/libs.versions.toml`**:
  ```toml
  [versions]
  version-name = "1.0.3-beta"
  version-code = "66"
  ```
- **`desktopApp/build.gradle.kts`**: Inherits `libs.versions.version.name.get()` automatically.
- **`conveyor.conf`**: Inherits Gradle config via dynamic evaluation (`#!./gradlew -q printConveyorConfig`).
- **`server/package.json`**: Update version if server bundle has modified dependencies.

### C. Local Test Verification
Run the core test suites to prevent regression in release artifacts:
```bash
# Engine tests (Rust core)
cargo nextest run --workspace

# Manifest & Sanitizer tests (Python & Kotlin)
python3 scripts/make_version_json.py --help
```

---

## 3. Deprecation & Breaking Changes Matrix

When preparing `version.json`, classify the release into one of two operational tiers:

| Release Tier | Manifest Parameters | Client Behavior | Use When |
| :--- | :--- | :--- | :--- |
| **Standard Release** | `minSupportedVersionCode = 0`<br>`isBreaking = false` | **Soft Nudge**: Modern dialog showing version transition, platform chip, and changelog. User can tap *"Skip this launch"*, which docks into an elevated top-bar pill. | Regular features, UI polish, routine bug fixes, dependency bumps. |
| **Breaking Protocol Release** | `minSupportedVersionCode = <target_code>`<br>`isBreaking = true` | **Friction Nudge**: Same dialog, but *"Skip this launch"* carries a 3-second grace countdown timer. | Upstream YouTube Music API breaking changes where older clients fail playback, critical crypto/security fixes. |

---

## 4. Changelog Standards (Conventional Commits)

Format entries strictly in `CHANGELOG.md` under the release header `## [X.Y.Z] — YYYY-MM-DD` (or `## [X.Y.Z-beta] — YYYY-MM-DD`).

### Required Structure:
```markdown
## [1.0.3-beta] — 2026-11-23

Summary paragraph written concisely in technical developer English.

### Added
- Scope: description of new capabilities (#PR_NUMBER).

### Changed
- Scope: architectural or behavioral changes (#PR_NUMBER).

### Fixed
- Scope: bug fix or regression remediation (#PR_NUMBER).

### Performance
- Scope: optimizations and memory efficiency (#PR_NUMBER).
```

### Style Rules:
- All bullet points start with a lowercase commit scope or bold prefix (e.g., `- **Audio Engine**: ...`).
- References to PRs or issues formatted as `(#123)`.
- **Zero emojis** anywhere in the file.

---

## 5. Artifact Packaging Matrix

Every release requires these exact artifact naming conventions:

| Platform | File Pattern | Architecture | Resolver Key |
| :--- | :--- | :--- | :--- |
| **Android Universal** | `Streamify-v<tag>.apk` | Universal (all ABIs) | `android`, `android-universal` |
| **Android Split** | `Streamify-v<tag>-arm64-v8a-release.apk` | ARM 64-bit | `android-arm64-v8a` |
| **Android Split** | `Streamify-v<tag>-armeabi-v7a-release.apk` | ARM 32-bit | `android-armeabi-v7a` |
| **Android Split** | `Streamify-v<tag>-x86_64-release.apk` | x86 64-bit | `android-x86_64` |
| **Android Vivo** | `Streamify-v<tag>-vivo-release.apk` | Universal (OriginOS) | `android-vivo` |
| **macOS** | `Streamify-<version>.dmg` | Apple Silicon + Intel | `macos`, `macos-universal` |
| **Windows** | `Streamify-<version>.msi` (or `.exe`) | x64 | `windows`, `windows-x64` |
| **Linux** | `streamify_<version>_amd64.deb` | x86_64 | `linux-deb`, `linux` |
| **Linux** | `Streamify-<version>-x86_64.AppImage` | x86_64 | `linux-appimage` |
| **iOS** | `Streamify-v<tag>-ios-arm64.zip` / `.ipa` | arm64 | `ios`, `ios-arm64` |
| **Web** | `Streamify-v<tag>-web-wasm.zip` | WebAssembly | `wasm` |

---

## 6. Manifest Generation & CDN Synchronization

The release pipeline executes `scripts/make_version_json.py` to construct the static `version.json` file uploaded to GitHub Release and mirrored to Fastly CDN.

### Command Execution:
```bash
# Standard Release
python3 scripts/make_version_json.py \
  --tag "v1.0.3-beta" \
  --repo "meraxes89/streamify-apk" \
  --sums release/SHA256SUMS \
  --notes release_body.md \
  --output release/version.json

# Breaking / Enforced Release
python3 scripts/make_version_json.py \
  --tag "v1.0.3-beta" \
  --repo "meraxes89/streamify-apk" \
  --sums release/SHA256SUMS \
  --notes release_body.md \
  --min-version-code 66 \
  --breaking \
  --output release/version.json
```

### Verification Checks:
1. `version.json` must be valid JSON: `jq . release/version.json`.
2. Every SHA-256 hash in `artifacts` must match `release/SHA256SUMS`.
3. Total payload size should be under 2 KB.

---

## 7. Step-by-Step Release Runbook

### Step 1: Create and Push Annotated Tag
```bash
# Tag format MUST start with 'v'
git tag -a v1.0.3-beta -m "release: v1.0.3-beta"
git push origin v1.0.3-beta
```

### Step 2: Monitor GitHub Actions Release Pipeline
Open GitHub Actions or monitor via CLI:
```bash
gh run list --workflow=Release
gh run watch
```
The pipeline automatically invokes:
- `_ci-engine.yml`: Compiles Rust audio core and runs nextest suite.
- `_ci-android.yml`: Builds release APKs.
- `_ci-desktop.yml`: Builds macOS DMG, Windows MSI, Linux DEB/AppImage.
- `_ci-ios.yml`: Builds iOS XCFrameworks and bundles.
- `_ci-wasm.yml`: Builds Web WASM package.
- `publish-release`: Hashes all assets, computes `SHA256SUMS`, generates `version.json`, and publishes the release.

### Step 3: Post-Release Verification & Smoke Test
1. **GitHub Release Page**: Verify all binary assets and `SHA256SUMS` and `version.json` are attached.
2. **CDN Endpoint Probe**:
   ```bash
   curl -sSL "https://raw.githubusercontent.com/meraxes89/streamify-apk/main/release/version.json" | jq .
   ```
3. **In-App Resolution**:
   Launch an older build connected to the internet and ensure the `StreamifyUpdateDialog` appears cleanly without layout shift or crash.

---

## 8. Incident Response & Emergency Procedures

### Scenario A: Defective Binary on One Platform (e.g. Linux packaging bug)
1. Do **NOT** delete the GitHub Release (breaks client auto-updaters).
2. Push a targeted hotfix build or re-run the failed platform job.
3. If necessary, re-run `make_version_json.py` omitting the broken platform key so other platforms update unimpeded.

### Scenario B: Accidental Hard Lockout
If an improper `minSupportedVersionCode` was released that locks users out:
1. Update `version.json` in the release assets immediately setting `"minSupportedVersionCode": 0` and `"isBreaking": false`.
2. Because client-side `UpdateResolver` probes Tier 1 unmetered static CDN, clients will fetch the unblocked manifest within minutes.
