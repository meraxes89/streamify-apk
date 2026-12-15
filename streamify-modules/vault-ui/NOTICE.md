# NOTICE — :streamify-vault-ui

This module is an adaptation of the TeleDrive open-source Compose file-explorer
UI (`:ui` foundation), transplanted and rewired behind Streamify Vault seam
interfaces per RFC-008 / ADR-034. Upstream research clones audited Dec 2026:
TeleDrive `a1717e1d`, Findex `ae8602eb`, AdbFileManager `933e2e93`
(see `docs/rfc/RFC-008-vault-ui-foundation.md` for the keep/adapt/strip matrix).

- TeleDrive contributors — Apache License 2.0 (foundation structure, shell and
  browser mechanics adapted; Telegram/TDLib data layer, onboarding/auth,
  channels, proxy and backup flows excluded).
- Findex — Material 3 tonal-spot surface-container ladder adopted as the theme
  token system (`VaultLightColorScheme` / `VaultDarkColorScheme`).
- AdbFileManager — collapsible-pane pattern (236dp ↔ 72dp rail, state in the
  ViewModel) adapted; its Fluent design system was not adopted.

Liquid Glass components from the donors were excluded entirely. All vault
cryptography, sync, and transfer engine code remains Streamify's own in
`:streamify-vault-storage`.
