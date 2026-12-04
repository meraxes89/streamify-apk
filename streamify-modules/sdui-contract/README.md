# `:streamify-sdui-contract`

Pure-KMP schema & contract module (`com.streamify.sdui.contract`).
See [Engineer Instructions](../SDUI_ENGINEER_INSTRUCTIONS.md). The upstream architecture docs
`docs/nano/reply10.md` / `docs/nano/reply10.1.md` are not committed on this branch; this README
carries the distilled authoritative contract for this module.

## Allowed Dependencies
- Kotlin stdlib + `kotlinx-serialization-json` only. Zero Compose, Coroutines, Android, or app dependencies.

## Responsibilities
- `SduiScreenDocument`, `SduiSection`, `SduiChromeSpec`, `SduiMotionTier`, `SduiOverlaySpec`, `SduiEntryMode`
- `SduiNode` sealed hierarchy (layouts, tokenized atoms, `GlassCard`/`GradientBanner`/`HeroCollapseHeader`, domain widgets, `LocalSlot`, `LocalDataBoundList`)
- `SduiText` sealed hierarchy (`ResKey`, `LocalizedMap`, `TableRef`, `Plural`, `Literal`)
- `SduiA11ySpec`, `SduiSemanticRole`, `SduiLiveRegion`
- `SduiAction` & `SduiStateScope` (`EPHEMERAL_SCREEN`, `DEVICE_PERSISTED`, `PROFILE_PERSISTED`)
- `SduiExpr` / `SduiPredicate` AST
- `SduiPaginationSpec`
- `SduiPatch` (`INSERT_AFTER`, `REPLACE_SECTION`, `REMOVE_SECTION`, `UPDATE_STATE`, `AppendSectionItems`)
- `SignedEnvelope`, `SduiKillSwitch`, `SduiDiagnosticEvent`, `ShellConfig`
- Design token enums (`TypoToken`, `ColorToken`, `ElevationToken`, `ArtworkShapeToken`)

## Required Tests (`src/commonTest/`)
- JSON round-trip tests for every sealed subtype (`@SerialName` stability).
- Golden fixture deserialization tests matching `reply10.md` / `reply10.1.md` examples.
