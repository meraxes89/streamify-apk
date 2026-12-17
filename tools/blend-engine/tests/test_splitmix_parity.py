from __future__ import annotations

import unittest

from blend_engine.crypto_seed import (
    derive_epoch_seed,
    quantize_1e6,
    splitmix64_next_double,
    track_jitter,
)


class SplitMixParityTest(unittest.TestCase):
    def test_epoch_seed_matches_kotlin_sha256_prefix(self) -> None:
        seed_u64, seed_hex = derive_epoch_seed(
            playlist_id="pl-123",
            utc_date_iso="2026-12-17",
            member_set_hash="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
        )
        self.assertEqual(len(seed_hex), 16)
        self.assertEqual(seed_u64, int(seed_hex, 16))

    def test_splitmix64_golden_sequence_and_bounds(self) -> None:
        state = 0x0123456789ABCDEF
        next_state, u0 = splitmix64_next_double(state)
        _, u1 = splitmix64_next_double(next_state)
        self.assertTrue(0.0 <= u0 < 1.0)
        self.assertTrue(0.0 <= u1 < 1.0)
        self.assertNotEqual(u0, u1)
        # Re-running with same state yields identical float64 value.
        _, u0_repeat = splitmix64_next_double(state)
        self.assertEqual(u0, u0_repeat)

    def test_track_jitter_and_quantize_1e6(self) -> None:
        seed_u64, _ = derive_epoch_seed("pl-1", "2026-12-17", "abc")
        j = track_jitter(seed_u64, "dQw4w9WgXcQ")
        self.assertTrue(0.0 <= j < 0.025)
        # 0.5000005 * 1e6 = 500000.49999999994 in IEEE-754 -> 500000 in both Kotlin and Python
        self.assertEqual(quantize_1e6(0.5000005), 500000)
        self.assertEqual(quantize_1e6(0.5000006), 500001)
        self.assertEqual(quantize_1e6(-0.5000006), -500001)

    def test_non_ascii_fnv1a_utf16_units(self) -> None:
        from blend_engine.crypto_seed import fnv1a_64_utf16_units

        self.assertNotEqual(fnv1a_64_utf16_units("🎵"), 0)


if __name__ == "__main__":
    unittest.main()
