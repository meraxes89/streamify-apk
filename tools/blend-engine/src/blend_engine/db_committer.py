from __future__ import annotations

import logging
import time
from dataclasses import dataclass

import msgspec
import psycopg

from .config import BlendEngineConfig
from .models import (
    ActiveBlendJob,
    BlendCommitItem,
    BlendSessionMember,
    ImpressionHistoryRow,
    TasteHeadRow,
)

log = logging.getLogger(__name__)
_encoder = msgspec.json.Encoder()


@dataclass(slots=True)
class BootstrapSnapshot:
    taste_heads: list[TasteHeadRow]
    active_jobs: list[ActiveBlendJob]


def fetch_bootstrap_snapshot(config: BlendEngineConfig) -> BootstrapSnapshot:
    with psycopg.connect(config.db_url, prepare_threshold=None) as conn:
        with conn.cursor() as cur:
            cur.execute(
                """
                SELECT user_id::text, capsule_rev, capsule_sha256, storage_path
                FROM public.user_taste_heads
                ORDER BY user_id ASC
                """
            )
            heads = [
                TasteHeadRow(
                    user_id=row[0],
                    capsule_rev=int(row[1]),
                    capsule_sha256=row[2],
                    storage_path=row[3],
                )
                for row in cur.fetchall()
            ]

            cur.execute(
                """
                SELECT
                    bs.playlist_id::text,
                    bs.member_set_hash,
                    bs.blend_epoch,
                    COALESCE((
                        SELECT jsonb_agg(
                            jsonb_build_object('user_id', u.uid::text, 'display_name', pr.display_name)
                            ORDER BY u.uid::text
                        )
                        FROM (
                            SELECT p.user_id AS uid
                            UNION
                            SELECT pm.user_id AS uid
                            FROM public.playlist_members pm
                            WHERE pm.playlist_id = p.id AND pm.removed_at IS NULL
                        ) u
                        LEFT JOIN public.profiles pr ON pr.id = u.uid
                    ), '[]'::jsonb) AS members,
                    COALESCE((
                        SELECT jsonb_agg(v.track_id ORDER BY v.track_id)
                        FROM public.blend_track_vetoes v
                        WHERE v.playlist_id = bs.playlist_id
                    ), '[]'::jsonb) AS vetoes,
                    COALESCE((
                        SELECT jsonb_agg(
                            jsonb_build_object(
                                'track_id', ih.track_id,
                                'last_served_date', ih.last_served_date::text,
                                'serve_streak', ih.serve_streak
                            )
                            ORDER BY ih.track_id
                        )
                        FROM public.blend_impression_history ih
                        WHERE ih.playlist_id = bs.playlist_id
                          AND ih.last_served_date >= CURRENT_DATE - 3
                    ), '[]'::jsonb) AS impressions
                FROM public.blend_sessions bs
                JOIN public.playlists p ON p.id = bs.playlist_id
                WHERE bs.status = 'active'
                  AND NOT p.deleted
                  AND p.playlist_kind = 'blend'
                  AND (
                      bs.last_opened_at >= now() - make_interval(days => %s)
                      OR bs.last_assembled_at IS NULL
                  )
                ORDER BY bs.playlist_id ASC
                """,
                (config.active_window_days,),
            )

            jobs: list[ActiveBlendJob] = []
            for row in cur.fetchall():
                members = tuple(
                    BlendSessionMember(user_id=m["user_id"], display_name=m.get("display_name"))
                    for m in (row[3] or [])
                )
                vetoes = tuple(row[4] or [])
                impressions = tuple(
                    ImpressionHistoryRow(
                        track_id=imp["track_id"],
                        last_served_date=imp["last_served_date"],
                        serve_streak=int(imp["serve_streak"]),
                    )
                    for imp in (row[5] or [])
                )
                jobs.append(
                    ActiveBlendJob(
                        playlist_id=row[0],
                        member_set_hash=row[1],
                        blend_epoch=int(row[2]),
                        members=members,
                        vetoed_track_ids=vetoes,
                        impression_history=impressions,
                    )
                )

    return BootstrapSnapshot(taste_heads=heads, active_jobs=jobs)


def commit_blend_batches(
    commits: list[BlendCommitItem],
    config: BlendEngineConfig,
) -> tuple[int, int]:
    if not commits or config.dry_run:
        return 0, 0

    total_applied = 0
    total_stale = 0
    chunk_size = max(1, config.batch_chunk_size)

    with psycopg.connect(config.db_url, prepare_threshold=None) as conn:
        for start in range(0, len(commits), chunk_size):
            chunk = commits[start : start + chunk_size]
            payload_json = _encoder.encode(chunk).decode("utf-8")
            with conn.transaction():
                with conn.cursor() as cur:
                    cur.execute("SET LOCAL statement_timeout = '30s'")
                    cur.execute("SET LOCAL synchronous_commit = 'local'")
                    cur.execute("SELECT private.apply_daily_blend_batch(%s::jsonb)", (payload_json,))
                    res = cur.fetchone()[0]
                    total_applied += int(res.get("applied", 0))
                    total_stale += int(res.get("skipped_stale", 0))

            if len(commits) > 200 and start + chunk_size < len(commits):
                time.sleep(config.inter_chunk_sleep_ms / 1000.0)

    log.info("B4 batch commit complete: applied=%d skipped_stale=%d", total_applied, total_stale)
    return total_applied, total_stale
