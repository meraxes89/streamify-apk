# Third-party notices

Streamify includes adapted copies of the following third-party work.

## Ponytail

- **Project:** [DietrichGebert/ponytail](https://github.com/DietrichGebert/ponytail)
- **Version:** 5.3.3
- **Pinned commit:** `ebd8654c2c627f721eb8f9c0d1bd4090a29f9e10` (2026-11-22)
- **License:** MIT (reproduced below)
- **Files adapted:**
  - `.agents/skills/ponytail/SKILL.md`
  - `.agents/skills/ponytail-review/SKILL.md`
  - `.agents/skills/ponytail-audit/SKILL.md`
  - `.agents/skills/ponytail-debt/SKILL.md`
  - `.agents/skills/ponytail-gain/SKILL.md`
  - `.agents/skills/ponytail-help/SKILL.md`

The Streamify copies are adapted for this repository: project precedence and
non-negotiables, the no-auto-build rule, subsystem scoping, the `core`
submodule in the debt scan, the `shortcut:` marker convention, and removal of
plugin-specific persistent mode switching. The upstream benchmark figures in
`ponytail-gain` are a static snapshot and are not Streamify measurements.

See [docs/playbooks/PONYTAIL.md](docs/playbooks/PONYTAIL.md) for the contract
and update procedure.

## maxrave-dev/core

- **Project:** [maxrave-dev/core](https://github.com/maxrave-dev/core)
- **Pinned upstream commit:** `8413a257cbe45d102a9f101f2760e35b549e4d9e`
- **Local lineage:** Absorbed in-tree with Streamify patch series `0001`–`0044` applied ([ADR-039](docs/adr/ADR-039-absorb-core-first-party.md))
- **License:** GNU General Public License v3.0 (GPL-3.0); see [`core/LICENSE`](core/LICENSE)
- **Location:** `core/` (`common`, `data`, `domain`, `media/*`, `service/*`)

## vivizzz007/vivi-music (lyrics providers)

- **Project:** [vivizzz007/vivi-music](https://github.com/vivizzz007/vivi-music)
- **Pinned upstream commit:** `59f6148d93acd6ee9f2efee02407ef9f24db710d`
- **License:** GNU General Public License v3.0 (GPL-3.0); see `LICENSE` in the upstream repository. Adapted files retain their per-file GPL-3.0 notices; this combined work is distributed under AGPL-3.0-or-later per the GPLv3 section 13 combination permission. (Maintainer confirmation of this wording is a merge gate — see the PR description.)
- **Files adapted:**
  - `composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/lyrics/KrcLyrics.kt` — KuGou KRC decode/word conversion, adapted from upstream `lyricsProvider/.../kugou/KuGou.kt`
  - `composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/lyrics/LrcCxLyricsProvider.kt` — api.lrc.cx search/selection, adapted from upstream `LrcCxLyricsProvider.kt`
  - `composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/lyrics/PaxsenixLyricsProvider.kt` — Paxsenix lyrics-response field handling and syllable conversion, adapted from upstream `lyricsProvider/.../paxsenix/Paxsenix.kt` (track search rewritten against Apple's keyless iTunes Search API; upstream's scraped Apple JWT search is **not** used)

### MIT License (Ponytail)

```
MIT License

Copyright (c) 2026 DietrichGebert

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
