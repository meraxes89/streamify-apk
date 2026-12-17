from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True, slots=True)
class BlendEngineConfig:
    db_url: str
    supabase_url: str
    service_role_key: str
    capsule_cache_dir: Path
    dry_run: bool = False
    active_window_days: int = 21
    batch_chunk_size: int = 50
    inter_chunk_sleep_ms: int = 50
    min_als_users: int = 25
    min_als_tracks_df2: int = 150
    min_als_edges: int = 1000
    random_seed: int = 20261217

    @classmethod
    def from_env(cls) -> BlendEngineConfig:
        cache_dir = Path(
            os.environ.get(
                "BLEND_CAPSULE_CACHE_DIR",
                str(Path.home() / ".cache" / "streamify-blend" / "capsules"),
            )
        )
        dry_run_raw = os.environ.get("BLEND_DRY_RUN", "false").strip().lower()
        return cls(
            db_url=os.environ.get("SUPABASE_DB_URL", "").strip(),
            supabase_url=os.environ.get("SUPABASE_URL", "").strip().rstrip("/"),
            service_role_key=os.environ.get("SUPABASE_SERVICE_ROLE_KEY", "").strip(),
            capsule_cache_dir=cache_dir,
            dry_run=dry_run_raw in {"1", "true", "yes"},
        )
