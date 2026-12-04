# `:streamify-sdui-contract`

Pure-KMP schema & contract module (`com.streamify.sdui.contract`).
See [Engineer Instructions](../SDUI_ENGINEER_INSTRUCTIONS.md). The upstream architecture docs
`docs/nano/reply10.md` / `docs/nano/reply10.1.md` are not committed on this branch; this README
carries the distilled authoritative contract for this module.

## Allowed Dependencies
- Kotlin stdlib + `kotlinx-serialization-json` only. Zero Compose, Coroutines, Android, or app dependencies.

## Wire Model
- `SduiScreenDocument` — the root. **Flat section model**: `sections: List<SduiSection>` is never
  nested; trees live inside each section's `children` (`SduiLimits.MAX_TREE_DEPTH = 8`).
  Carries `state` bindings (3-tier `SduiStateScope`), `experiments` (materialized at runtime into
  state refs `exp.<name>`), `triggers`, string `tables`, `chrome`, optional bottom-sheet `overlay`.
- `SduiNode` sealed hierarchy, **five families** (discriminator `"type"`, snake_case `@SerialName`):
  1. Layouts — `v_stack`, `h_stack`, `box_overlay`, `grid`, `horizontal_carousel`, `spacer`
  2. Atoms — `token_text`, `token_button`, `filter_chip`, `badge_pill`, `progress_bar`, `token_icon`, `artwork_image`
  3. Composites — `glass_card`, `gradient_banner`, `hero_collapse_header`
  4. Domain widgets — `track_row`, `media_card` (rendered by the app through `SduiComposePorts`)
  5. Hybrid data — `local_slot`, `local_data_bound_list` (app-provided content; server-authored
     fallback/loading/empty trees; `local_data_bound_list` carries `itemTemplate` whose nodes may
     reference `item.<field>` state refs and an optional generation-guarded `SduiPaginationSpec`)
  Every node carries a trailing `meta: SduiNodeMeta` (optional `id`, `a11y`, `visibleWhen`, `testTag`).
- `SduiText` sealed: `res` (native string table), `map` (BCP-47 → template), `table` (document
  tables), `plural` (CLDR categories via `SduiPluralForms`, mandatory `other`), `literal`.
- `SduiExpr` / `SduiPredicate` — closed, side-effect-free ASTs (literals, state refs, unary/binary
  ops, `Cond`; predicates: `not`/`all`/`any`/`cmp`). Structural `depth()`/`collectRefs()` helpers;
  `SduiLimits.MAX_EXPR_DEPTH = 5` applies to both.
- `SduiAction` sealed: `navigate`, `open_url`, `emit`, `set_state`, `copy`, `custom`.
- `SduiPatch` sealed: `insert_after`, `replace_section`, `remove_section`, `update_state`,
  `append_section_items`; shipped as `SduiPatchDocument(screenId, baseRevision, patches)`.
- `SignedEnvelope` — Ed25519 transport: `payload` (canonical JSON, verbatim), `payloadSha256`
  (cold-boot fast path), `signature` (Base64 of the raw 64-byte signature over `signingMessage()`),
  `timestampMs`/`expiresAtMs` acceptance window, `nonce` replay guard. The signing framing is
  FROZEN: `sdui-envelope-v1|schemaVersion|keyId|algorithm|timestampMs|expiresAtMs|nonce|payloadSha256`
  (null expiry encodes as an empty segment). Studio signs exactly this string; core verifies it.
- `SduiKillSwitch`, `ShellConfig` (deep-link allowlist, `httpsOnly`, breaker threshold, telemetry
  capacity), `SduiDiagnosticEvent` — runtime control plane types.
- Design tokens: `TypoToken`, `ColorToken`, `ElevationToken`, `ArtworkShapeToken` (+ `SduiEdgeInsets`,
  alignment/content-scale/gradient/overflow enums), all with lowercase-snake wire names.

## Canonical JSON
`SduiContractJson` is the only sanctioned codec: `encodeDefaults = false` (minified canonical
output), `explicitNulls = false`, `ignoreUnknownKeys = true` (forwards-compatibility:
`schemaVersion - 1` payloads decode), `classDiscriminator = "type"`. Helpers:
`encodeScreen`/`decodeScreen`, `encodePatchDocument`/`decodePatchDocument`,
`encodeEnvelope`/`decodeEnvelope`.

## Identifier Grammars & Limits
`SduiIds` (screen/section/node/slot/source ids, dotted `STATE_REF`) and `SduiLimits`
(`MAX_SECTIONS = 60`, `MAX_TREE_DEPTH = 8`, `MAX_TOTAL_NODES = 600`, `MAX_PAYLOAD_BYTES = 256 KiB`,
`MAX_EXPR_DEPTH = 5`, `MAX_SECTIONS_PER_PATCH = 10`) are shared with `SduiValidator`
(`:streamify-sdui-core`) and the studio DSL.

## Tests (`src/commonTest/`)
114 tests: JSON round-trip for every sealed leaf of every hierarchy (constructor-complete,
discriminator-pinned), byte-exact canonical re-encode of the golden home-screen fixture,
golden `SignedEnvelope` framing vectors, unknown-key forwards-compatibility, depth/collectRefs
semantics at the `MAX_EXPR_DEPTH` boundary, id-grammar accept/reject tables, enum wire-name pins.

## Building
Pre-integration standalone (mirrors the root catalog via the module-local
[settings.gradle.kts](settings.gradle.kts); requires an Android SDK for the `android` target —
`jvmTest` runs on any JDK):

```bash
cd streamify-modules/sdui-contract && ../../gradlew jvmTest
```

Post-integration the root `settings.gradle.kts` wires this module (nested settings files are then
ignored) — suggested include:

```kotlin
include(":streamify-sdui-contract")
project(":streamify-sdui-contract").projectDir = File(streamifyDir, "sdui-contract")
```
