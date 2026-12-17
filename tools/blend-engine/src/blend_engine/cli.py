from __future__ import annotations

import asyncio
import logging
from datetime import UTC, datetime
from pathlib import Path

from .als_trainer import build_model_bundle_tar_zst, train_als_and_voyager
from .batch_assembler import assemble_batch
from .config import BlendEngineConfig
from .db_committer import commit_blend_batches, fetch_bootstrap_snapshot
from .storage_sync import sync_capsules_delta, upload_model_bundle

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s [%(name)s] %(message)s",
)
log = logging.getLogger("blend_engine.cli")


async def run_async(config: BlendEngineConfig) -> int:
    if not config.db_url:
        raise RuntimeError("SUPABASE_DB_URL is required")

    snapshot = fetch_bootstrap_snapshot(config)
    log.info(
        "Bootstrap fetched: taste_heads=%d active_blends=%d dry_run=%s",
        len(snapshot.taste_heads),
        len(snapshot.active_jobs),
        config.dry_run,
    )
    if not snapshot.active_jobs:
        log.info("Zero active Blends within %dd window; exiting fast.", config.active_window_days)
        return 0

    capsules = await sync_capsules_delta(snapshot.taste_heads, config)
    artifacts = train_als_and_voyager(capsules, config)
    log.info(
        "Model regime=%s lambda_collab=%.4f active_users=%d tracks_df2=%d edges=%d",
        artifacts.regime,
        artifacts.lambda_collab,
        artifacts.n_active_users,
        artifacts.n_tracks_df2,
        artifacts.n_edges,
    )

    utc_date_iso = datetime.now(UTC).strftime("%Y-%m-%d")
    commits = assemble_batch(
        jobs=snapshot.active_jobs,
        capsules_by_user=capsules,
        artifacts=artifacts,
        utc_date_iso=utc_date_iso,
        config=config,
    )
    log.info("Assembled %d/%d active Blend slates", len(commits), len(snapshot.active_jobs))

    if config.dry_run:
        log.info("Dry run enabled; skipping DB commit and ml-artifacts upload.")
        return 0

    applied, stale = commit_blend_batches(commits, config)
    bundle_path = Path(config.capsule_cache_dir).parent / "model_bundle_v1.tar.zst"
    bundle_bytes = build_model_bundle_tar_zst(artifacts, utc_date_iso, applied, bundle_path)
    await upload_model_bundle(bundle_bytes, config)
    log.info("Finished B4 run: applied=%d skipped_stale=%d bundle_bytes=%d", applied, stale, len(bundle_bytes))
    return 0


def main() -> None:
    config = BlendEngineConfig.from_env()
    raise SystemExit(asyncio.run(run_async(config)))


if __name__ == "__main__":
    main()
