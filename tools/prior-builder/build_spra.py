#!/usr/bin/env python3
"""
Builds a binary `SPRA v1` PublicPriorAsset from normalized public artist/genre metadata.
Zero user data. Enforces <= 650 KB gzipped and <= 2.2 MB decoded RAM budgets.
"""

import argparse
import gzip
import hashlib
import json
import struct
from pathlib import Path

SIP_K0 = 0x535052415F323032
SIP_K1 = 0x365F5052494F5221
MASK64 = 0xFFFFFFFFFFFFFFFF
MAX_COMPRESSED_BYTES = 650 * 1024
MAX_RAM_BYTES = 2_200_000


def _rotl64(x: int, b: int) -> int:
    return ((x << b) | (x >> (64 - b))) & MASK64


def siphash24(data: bytes, k0: int = SIP_K0, k1: int = SIP_K1) -> int:
    v0 = 0x736F6D6570736575 ^ k0
    v1 = 0x646F72616E646F6D ^ k1
    v2 = 0x6C7967656E657261 ^ k0
    v3 = 0x7465646279746573 ^ k1

    def sipround():
        nonlocal v0, v1, v2, v3
        v0 = (v0 + v1) & MASK64
        v1 = _rotl64(v1, 13) ^ v0
        v0 = _rotl64(v0, 32)
        v2 = (v2 + v3) & MASK64
        v3 = _rotl64(v3, 16) ^ v2
        v0 = (v0 + v3) & MASK64
        v3 = _rotl64(v3, 21) ^ v0
        v2 = (v2 + v1) & MASK64
        v1 = _rotl64(v1, 17) ^ v2
        v2 = _rotl64(v2, 32)

    blocks = len(data) // 8
    for i in range(blocks):
        m = int.from_bytes(data[i * 8 : (i + 1) * 8], "little")
        v3 ^= m
        sipround()
        sipround()
        v0 ^= m

    b = (len(data) & 0xFF) << 56
    tail = data[blocks * 8 :]
    for idx, byte in enumerate(tail):
        b |= byte << (idx * 8)

    v3 ^= b
    sipround()
    sipround()
    v0 ^= b
    v2 ^= 0xFF
    for _ in range(4):
        sipround()

    raw = v0 ^ v1 ^ v2 ^ v3
    return struct.unpack("<q", raw.to_bytes(8, "little"))[0]


def build_spra_v1(
    prior_version: int,
    genres: list[str],
    genre_edges: list[tuple[int, int, float]],
    artists: list[dict],
    music_prototypes: list[list[float]] | None = None,
) -> bytes:
    alias_entries: list[tuple[int, int]] = []
    conf_bits = bytearray(len(artists))
    primary_genres: list[int] = []

    for c_idx, art in enumerate(artists):
        bits = 0
        if art.get("ambiguous", False):
            bits |= 1
        if art.get("high_confidence", True):
            bits |= 2
        conf_bits[c_idx] = bits
        primary_genres.append(int(art.get("primary_genre_idx", -1)))
        for alias in art.get("aliases", []):
            h = siphash24(alias.strip().lower().encode("utf-8"))
            alias_entries.append((h, c_idx))

    alias_entries.sort(key=lambda pair: pair[0])

    adj: list[list[tuple[int, int]]] = [[] for _ in range(len(genres))]
    for src, dst, w in genre_edges:
        if 0 <= src < len(genres) and 0 <= dst < len(genres):
            q8 = max(0, min(255, int(round(w * 255.0))))
            adj[src].append((dst, q8))

    row_offsets = [0]
    edge_targets: list[int] = []
    edge_weights = bytearray()
    for row in adj:
        row.sort(key=lambda item: item[0])
        for dst, q8 in row:
            edge_targets.append(dst)
            edge_weights.append(q8)
        row_offsets.append(len(edge_targets))

    flags = 1 if music_prototypes is not None else 0
    sections = bytearray()
    for h, _ in alias_entries:
        sections.extend(struct.pack("<q", h))
    for _, c_idx in alias_entries:
        sections.extend(struct.pack("<i", c_idx))
    sections.extend(conf_bits)
    for g_idx in primary_genres:
        sections.extend(struct.pack("<h", g_idx))
    for off in row_offsets:
        sections.extend(struct.pack("<i", off))
    for dst in edge_targets:
        sections.extend(struct.pack("<h", dst))
    sections.extend(edge_weights)

    if music_prototypes is not None:
        for vec in music_prototypes:
            for val in vec[:5]:
                sections.append(max(0, min(255, int(round(val * 255.0)))))

    sha = hashlib.sha256(sections).digest()
    header = struct.pack(
        "<4sHHqiiii32s",
        b"SPRA",
        1,
        flags,
        prior_version,
        len(artists),
        len(alias_entries),
        len(genres),
        len(edge_targets),
        sha,
    )
    return bytes(header) + bytes(sections)


def main() -> None:
    parser = argparse.ArgumentParser(description="Build signed-ready SPRA v1 binary asset.")
    parser.add_argument("--input", type=Path, required=True, help="Normalized public prior JSON")
    parser.add_argument("--output", type=Path, required=True, help="Output .spra path")
    parser.add_argument("--version", type=int, default=1, help="Monotonic priorVersion")
    args = parser.parse_args()

    data = json.loads(args.input.read_text(encoding="utf-8"))
    raw = build_spra_v1(
        prior_version=args.version,
        genres=data.get("genres", []),
        genre_edges=[tuple(e) for e in data.get("genre_edges", [])],
        artists=data.get("artists", []),
        music_prototypes=data.get("music_prototypes"),
    )
    if len(raw) > MAX_RAM_BYTES:
        raise SystemExit(f"SPRA RAM budget exceeded: {len(raw)} > {MAX_RAM_BYTES}")

    gz = gzip.compress(raw, compresslevel=9)
    if len(gz) > MAX_COMPRESSED_BYTES:
        raise SystemExit(f"SPRA compressed budget exceeded: {len(gz)} > {MAX_COMPRESSED_BYTES}")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_bytes(raw)
    args.output.with_suffix(args.output.suffix + ".gz").write_bytes(gz)
    print(f"Built {args.output}: raw={len(raw)} B, gz={len(gz)} B")


if __name__ == "__main__":
    main()
