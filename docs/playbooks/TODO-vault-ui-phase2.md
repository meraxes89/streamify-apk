# TODO — Vault UI phase 2 (playback, export, selection, formats, folder upload, desktop pointers)

Branch: `feat/vault-ui-playback-export-selection` (off latest `main` @ `127771365`, which includes merged #642/#644). Local commits only — **do not push until told**.
Rule: one slice per commit. Full Gradle build is left to CI per AGENTS.md; `ktlint` on touched files when available.
Core edits ship as append-only `patches/core/0039-*.patch` (ADR-023): edit `core/` locally on top of the applied 0001–0038 series, diff, then reset `core/` pristine — never commit `core/` changes in place.

Findings source: read-only in-depth audit (2026-12-15) of folder upload, formats, offline playback, export, selection.

## Slices

- [x] 1. **Fix offline playback** (bug): Android `ResolvingDataSource` + Desktop mpv `extractPlayableUrl` ignore the vault `file://` URI and re-resolve `vault_private://<uuid>` as a YouTube id → error. Add vault branch in both (core patch 0039), propagate mime/video flag from coordinator, surface coordinator `Result` (currently discarded in `SharedViewModel`), verify offline file exists, release playback lease on player error. — core patch `0039-vault-private-playback` + coordinator `description`/`localFileExists` guard + `SharedViewModel` toast & Ended-lease release. (No mimeType field exists on `GenericMediaMetadata` — video flag rides `description == MERGING_DATA_TYPE.VIDEO`.)
- [x] 2. **Full-file export ("Save a copy")**: no export op in `VaultApi` today; "Download Offline" writes plaintext to a private dir. Add `exportFile(fileId, destination)` reusing the streaming decrypt loop retargeted to a user destination (SAF on Android, real save dialog on Desktop), inspector + selection-bar actions, original filename; fix preview export filename (extensionless `vault_preview_<id8>` today). — `VaultApi.exportFile` + `VaultExportPort` SPI (Android SAF stream / JVM file copy / iOS-Wasm unsupported stubs, bound in all platform modules); `ChainedTransferManager.downloadDecryptedToLocal` extracted from `executeDownload` (behavior preserved, `downloadDecryptedNow` for export); inspector "Save a copy outside Streamify" + selection-bar export with sequential per-file save-dialog queue (cancel aborts queue); preview exports now keep the original filename (`InlinePreviewHandle.fileName`); Desktop `fileSaverResult` is a real AWT SAVE dialog (was silently `~/<name>`).
- [x] 3. **Selection completion**: bulk download-offline/evict wiring (API already list-based), file-inspector Move button (folder-only today), clear selection on restore/empty-trash/category change (ghost-selection bug), select-all button + mobile Back-to-exit, count+size summary. — Selection-bar overflow menu (Select all visible / Download offline / Remove offline copies), file-inspector Move parity, VM clears selection in `setCategory`/`restoreFromTrash`/`emptyTrash` success paths, `PlatformBackHandler` exits selection before navigating, header label shows aggregate size + folder count (`selectedSizeLabel`).
- [x] 4. **Format polish**: Desktop mime probing (picker passes `mimeType=null` today → extension-only classification dumps many types in `OTHER`) + broader extension table in `VaultMediaClassifier`; allow preview of offline-cached IMAGE/DOCUMENT >16 MiB (size gate currently runs before the cache shortcut). — Desktop picker probes via `Files.probeContentType`/`URLConnection` fallback; classifier extension table widened (wmv/flv/ts/3gp, aiff/caf, svg/avif/tiff, office openxml + odt/ods/odp/rtf with correct docx mime, bz2/xz/zst/iso/dmg/jar/cab) + explicit-mime archive branches (bzip/zstd/iso9660/diskimage); `prepareInlinePreview` checks the offline cache before the 16 MiB gate for IMAGE/DOCUMENT (inspector gate mirrors it). First `VaultMediaClassifierTest`.
- [ ] 5. **Folder upload**: tree pickers (Android `OpenDocumentTree` + recursive `DocumentFile` walk, Desktop directory chooser + walk), `relativePath` on `VaultInputSource`, get-or-create nested folders, duplicate-name policy (pack-tx abort today), per-folder/per-file failure isolation, drag-and-drop accepts directories, FAB "Upload Folder".
- [ ] 6. **Desktop pointer parity**: shift-range + Ctrl+click toggle + secondary-click inspect via screen-level modifier tracking + `pointerInput` secondary-press handling (CMP common `detectTapGestures` has no modifier/secondary params — deferred from #642).

## Tests & docs (per slice / final)

- [ ] `VaultPhase1ViewModelTest` + `PlaybackOriginQuarantineTest` additions per slice (playback media-item construction, export delegation, selection clearing/range, classifier cases, folder-upload grouping).
- [ ] `docs/systems/S28-vault-storage.md` updated per slice; `CHANGELOG.md` Unreleased entry at the end.

## Verification

- `ktlint` clean on every touched Kotlin file (per-slice runs).
- Core patch applies cleanly on top of 0001–0038 locally (`git -C core apply --check` after reset+reapply simulation) — no core files committed.
- Gradle build/tests NOT run locally per AGENTS.md — CI gates `:composeApp:jvmTest` / `:composeApp:testAndroidHostTest` / `:streamify-vault-storage:jvmTest` after push.
