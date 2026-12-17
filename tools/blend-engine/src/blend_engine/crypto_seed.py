from __future__ import annotations

import hashlib
import math
import re

MASK64 = 0xFFFFFFFFFFFFFFFF
YT_ID_RE = re.compile(r"^[A-Za-z0-9_-]{11}$")


def quantize_1e6(x: float) -> int:
    """Round-half-towards-+inf at 1e-6 precision matching Kotlin Double.roundToLong()."""
    return int(math.floor(x * 1_000_000.0 + 0.5))


def derive_epoch_seed(
    playlist_id: str,
    utc_date_iso: str,
    member_set_hash: str,
) -> tuple[int, str]:
    digest = hashlib.sha256(f"{playlist_id}|{utc_date_iso}|{member_set_hash}".encode("utf-8")).digest()
    seed_u64 = int.from_bytes(digest[:8], "big", signed=False)
    return seed_u64, digest[:8].hex()


def splitmix64_next_double(state: int) -> tuple[int, float]:
    state = (state + 0x9E3779B97F4A7C15) & MASK64
    z = state
    z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & MASK64
    z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & MASK64
    z = (z ^ (z >> 31)) & MASK64
    return state, (z >> 11) * (2.0**-53)


def fnv1a_64_utf16_units(video_id: str) -> int:
    """Matches Kotlin Sha256Pure.trackJitter FNV-1a 64-bit hash over UTF-16 code units."""
    h = 0xCBF29CE484222325
    encoded = video_id.encode("utf-16-be")
    for idx in range(0, len(encoded), 2):
        unit = (encoded[idx] << 8) | encoded[idx + 1]
        h ^= unit
        h = (h * 0x100000001B3) & MASK64
    return h


def track_jitter(epoch_seed_u64: int, video_id: str) -> float:
    _, u = splitmix64_next_double(epoch_seed_u64 ^ fnv1a_64_utf16_units(video_id))
    return u * 0.025
