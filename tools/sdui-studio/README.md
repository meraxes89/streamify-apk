# `tools/sdui-studio`

Standalone JVM CLI for authoring, validating, diffing, and signing SDUI bundles (`com.streamify.sdui.studio`).
See [Engineer Instructions](../../streamify-modules/SDUI_ENGINEER_INSTRUCTIONS.md). The upstream architecture docs
`docs/nano/reply10.md` / `docs/nano/reply10.1.md` are not committed on this branch; this README
carries the distilled authoritative contract for this module.

## Allowed Dependencies
- `:streamify-sdui-contract`, `:streamify-sdui-core` (for `SduiValidator`), `kotlinx-serialization-json`.
- JVM-only tool: `java.security` (Ed25519) and `java.io` CLI I/O live here, never in the KMP modules.

## Type-Safe DSL (`dsl/`)
`sduiScreen("home") { section("hero") { glassCard { tokenText(lit("Hello")) } ; localSlot("continue") ; localDataBoundList("feed") { tokenText(res("row_title", ref("item.title"))) } } }` —
scoped builders mirror the contract exactly (screens → sections → nodes; container scopes only
accept nodes), with factory helpers for text (`lit`/`res`/`localized`/`tableText`/`plural`),
expressions (`ref`/`bool`/`int`/`dbl`/`str`/`listLit` + operator sugar), predicates
(`allOf`/`anyOf`/`not`/`eq`…`contains`) and actions (`navigate`/`openUrl`/`emitEvent`/`setState`/
`copyText`/`customAction`). DSL compiler rules throw `SduiDslException`: id grammars, unique
section/node ids (overlay included), non-empty `itemTemplate`, at least one experiment variant,
table values limited to map/literal.

## Canonical JSON (`canonical/`)
`CanonicalJson.encode` is the canonical minified compiler output (`SduiContractJson`, defaults and
nulls omitted) plus `payloadBytes`/`fitsBudget` helpers for the 256 KiB wire budget.

## Validator Runner (`validate/`)
`ValidatorRunner.run(payloadJson, shell)` → decode + full `SduiValidator` rule matrix with a
human-readable report and process exit-code mapping (decode failures vs validation failures).

## Backwards-Compatibility Diff (`diff/`)
`SchemaDiff.diff(oldJson, newJson)` — `schemaVersion - 1` compatibility gate: BREAKING (version
downgrade, old payload undecodable), WARNING (sections/state refs/experiment variants/table keys
removed, version jumps), INFO (additions, newly introduced node discriminators, >50% node growth).

## Ed25519 Signing (`sign/`)
`Ed25519Keys.generate()` (raw 32-byte seed + public hex), `EnvelopeSigner.sign(payload)` producing
`SignedEnvelope` over the frozen `sdui-envelope-v1` framing with raw-byte signatures (Base64), and
`JvmEd25519CryptoPort` — a JVM `SduiCryptoPort` adapter usable by CI self-checks and by
`sdui-core`'s `SduiEnvelopeVerifier` (the test suite proves the framing end-to-end with real
JVM Ed25519 sign → verify).

## CLI (`cli/Main.kt`)
```
sdui-studio validate <bundle.json> [--shell shell.json]   # exit 1 on validation errors
sdui-studio diff <old.json> <new.json>                    # exit 1 on BREAKING findings
sdui-studio sign <payload.json> --key <seedHex> --key-id <id> [--expires-in-ms n]
sdui-studio keygen                                       # keyId + publicHex + seedHex
sdui-studio schema                                       # full discriminator inventory
```

## Tests (`src/test/kotlin/`) — 60 tests
DSL-vs-hand-built deep equality, compiler-rule exceptions, canonical minification, validator
runner reports/exit codes, schema-diff rule matrix, and the Ed25519 envelope suite (keygen sizes,
sign → `SduiEnvelopeVerifier.verify == Valid` with real JVM crypto, tamper → `SHA_MISMATCH`/
`BAD_SIGNATURE`, expiry, replay).

## Building
```bash
cd tools/sdui-studio && ../../gradlew test          # unit tests
cd tools/sdui-studio && ../../gradlew run --args="keygen"
```
Standalone settings mirror the root catalog and project paths (see [settings.gradle.kts](settings.gradle.kts)).
