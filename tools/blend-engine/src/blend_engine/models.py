from __future__ import annotations

import msgspec


class TrackSeedMeta(msgspec.Struct, kw_only=True, forbid_unknown_fields=False):
    t: str
    a: str
    aid: str | None = None
    al: str | None = None
    d: int
    th: str | None = None
    ex: bool = False
    bpm: int | None = None
    en: float | None = None


class CapsuleAcousticProfile(msgspec.Struct, kw_only=True, forbid_unknown_fields=False):
    mean_bpm: float | None = None
    std_bpm: float | None = None
    mean_energy: float | None = None
    mean_loudness_db: float | None = None


class CapsuleFamiliarTrack(msgspec.Struct, kw_only=True, forbid_unknown_fields=False):
    id: str
    norm_score: float
    raw_weight: float
    fast_share: float = 0.0
    liked: bool = False


class CapsuleDiscoveryTrack(msgspec.Struct, kw_only=True, forbid_unknown_fields=False):
    id: str
    bridge_score: float
    edge_kind: str = "RDAMVM_HOP1"
    seed_id: str | None = None


class CapsuleArtistAffinity(msgspec.Struct, kw_only=True, forbid_unknown_fields=False):
    id: str
    name: str | None = None
    norm_score: float
    is_anchor: bool = False


class CapsuleGenreAffinity(msgspec.Struct, kw_only=True, forbid_unknown_fields=False):
    genre: str
    norm_score: float


class CapsuleCoPlayEdge(msgspec.Struct, kw_only=True, forbid_unknown_fields=False):
    a: str
    b: str
    w: float


class TasteCapsuleV1(msgspec.Struct, kw_only=True, forbid_unknown_fields=False):
    v: int = 1
    source_cursor: int = 0
    generated_at_ms: int = 0
    effective_play_mass: float = 0.0
    memory_horizon_mix: float = 0.0
    trait_vector: list[float] = []
    acoustic_profile: CapsuleAcousticProfile = msgspec.field(default_factory=CapsuleAcousticProfile)
    familiar_tracks: list[CapsuleFamiliarTrack] = []
    discovery_candidates: list[CapsuleDiscoveryTrack] = []
    top_artists: list[CapsuleArtistAffinity] = []
    top_genres: list[CapsuleGenreAffinity] = []
    co_play_edges: list[CapsuleCoPlayEdge] = []
    vetoed_video_ids: list[str] = []
    vetoed_artist_ids: list[str] = []
    track_catalog: dict[str, TrackSeedMeta] = {}


class TasteHeadRow(msgspec.Struct, frozen=True):
    user_id: str
    capsule_rev: int
    capsule_sha256: str
    storage_path: str


class ImpressionHistoryRow(msgspec.Struct, frozen=True):
    track_id: str
    last_served_date: str
    serve_streak: int


class BlendSessionMember(msgspec.Struct, frozen=True):
    user_id: str
    display_name: str | None = None


class ActiveBlendJob(msgspec.Struct, frozen=True):
    playlist_id: str
    member_set_hash: str
    blend_epoch: int
    members: tuple[BlendSessionMember, ...]
    vetoed_track_ids: tuple[str, ...] = ()
    impression_history: tuple[ImpressionHistoryRow, ...] = ()


class BlendPairwiseMatchV1(msgspec.Struct, kw_only=True):
    user_a: str
    user_b: str
    match_pct: int | None
    shared_artist_names: list[str] = []
    anchor_track_id: str | None = None


class BlendMemberStatV1(msgspec.Struct, kw_only=True):
    user_id: str
    track_count: int
    warming_up: bool = False


class BlendStoryPayloadV1(msgspec.Struct, kw_only=True):
    vibe_archetype: str
    anchor_track_id: str | None = None
    anchor_track_title: str | None = None
    anchor_track_artist: str | None = None
    anchor_contributors: list[str] = []
    top_shared_artists: list[str] = []
    member_signatures: dict[str, str] = {}


class BlendOverlayV1(msgspec.Struct, kw_only=True):
    v: int = 1
    epoch_seed_hex: str
    computed_by: str = "batch_b4"
    is_provisional: bool = False
    group_match_pct: int
    pairwise_scores: list[BlendPairwiseMatchV1]
    member_stats: list[BlendMemberStatV1]
    story: BlendStoryPayloadV1
    track_attributions: dict[str, list[str]]


class BlendSlateTrackPayload(msgspec.Struct, kw_only=True):
    video_id: str
    title: str
    artist_name: str
    album_name: str | None = None
    duration_sec: int
    thumb_url: str | None = None
    primary_contributor: str


class BlendCommitItem(msgspec.Struct, kw_only=True):
    playlist_id: str
    expected_blend_epoch: int
    tracks: list[BlendSlateTrackPayload]
    overlay_v1: BlendOverlayV1
    match_pct: int
