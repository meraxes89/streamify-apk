# `tools/sdui-studio`

Standalone JVM CLI for authoring, validating, diffing, and signing SDUI bundles (`com.streamify.sdui.studio`).
See [Engineer Instructions](../../streamify-modules/SDUI_ENGINEER_INSTRUCTIONS.md). The upstream architecture docs
`docs/nano/reply10.md` / `docs/nano/reply10.1.md` are not committed on this branch; this README
carries the distilled authoritative contract for this module.

## Allowed Dependencies
- `:streamify-sdui-contract`, `:streamify-sdui-core` (for `SduiValidator`), `kotlinx-serialization-json`.

## Responsibilities
- Type-safe Kotlin DSL (`sduiScreen("...") { ... }`, `section(...)`, `glassCard`, `tokenText`, `localSlot`, `localDataBoundList`).
- Canonical minified JSON compiler.
- Validator runner (`SduiValidator` + a11y icon-only `contentDescription` gate).
- Backwards-compatibility schema diff against `schemaVersion - 1`.
- Ed25519 envelope signing helper for CI (`SignedEnvelope` with raw-byte signature).
