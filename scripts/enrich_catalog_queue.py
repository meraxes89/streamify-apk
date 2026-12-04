#!/usr/bin/env python3
"""Permanent residential-IP catalog enrichment drainer for catalog_enrichment_queue.

Reads SUPABASE_PROJECT_REF and SUPABASE_ACCESS_TOKEN from environment or .env.local,
claims queued tracks in batches, resolves metadata via local server-rs (/api/yt/next),
direct YTM InnerTube (/next), or YouTube oEmbed fallback, and upserts into track_index
at meta_tier = 2.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import json
import math
import os
import re
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from pathlib import Path
from typing import Any

USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36"
)
YTM_NEXT_URL = "https://music.youtube.com/youtubei/v1/next?prettyPrint=false"
OEMBED_URL = "https://www.youtube.com/oembed"
YTIMG_HQ_RE = re.compile(r"^(https?://i\.ytimg\.com/vi/[^/]+/)hqdefault\.jpg(\?.*)?$", re.IGNORECASE)
TOPIC_COPYRIGHT_YEAR_RE = re.compile(
    r"(?:℗|©|\(P\)|\(C\)|Released\s+on:\s*)\s*(19[5-9]\d|20[0-3]\d)",
    re.IGNORECASE,
)
UTILITY_TITLE_RE = re.compile(
    r"\b(white\s*noise|brown\s*noise|pink\s*noise|rain\s*sounds?|sleep\s*sounds?|asmr|10\s*hours?)\b",
    re.IGNORECASE,
)
PODCAST_TITLE_RE = re.compile(r"\b(podcast|full\s*episode|ep\.?\s*\d+)\b", re.IGNORECASE)


@dataclass(frozen=True)
class ResolvedTrack:
    track_id: str
    external_id: str
    title: str
    artist: str | None
    album: str | None
    thumb_url: str | None
    duration_sec: int | None
    source: str
    release_year: int | None = None
    language_tag: str | None = None
    content_type: str = "MUSIC"
    popularity_log_tier: int | None = None


def extract_topic_copyright_year(text: str | None) -> int | None:
    if not text:
        return None
    match = TOPIC_COPYRIGHT_YEAR_RE.search(text)
    if not match:
        return None
    year = int(match.group(1))
    return year if 1950 <= year <= 2035 else None


def infer_language_tag(title: str, artist: str | None = None) -> str | None:
    sample = f"{title} {artist or ''}"
    has_cjk = False
    for ch in sample:
        code = ord(ch)
        if 0x0900 <= code <= 0x097F:
            return "hi"
        if 0x0A00 <= code <= 0x0A7F:
            return "pa"
        if (0x3040 <= code <= 0x309F) or (0x30A0 <= code <= 0x30FF):
            return "ja"
        if 0xAC00 <= code <= 0xD7AF:
            return "ko"
        if 0x0600 <= code <= 0x06FF:
            return "ar"
        if 0x0400 <= code <= 0x04FF:
            return "ru"
        if 0x4E00 <= code <= 0x9FFF:
            has_cjk = True
    return "zh" if has_cjk else None


def classify_content_type(title: str, duration_sec: int | None) -> str:
    dur = duration_sec or 0
    if dur >= 900 and UTILITY_TITLE_RE.search(title):
        return "AMBIENT_UTILITY"
    if dur >= 1500 and PODCAST_TITLE_RE.search(title):
        return "PODCAST"
    return "MUSIC"


def compute_popularity_log_tier(view_count: int | None) -> int | None:
    if view_count is None or view_count <= 0:
        return None
    return max(0, min(10, int(math.floor(math.log10(view_count)))))


def load_env_file(env_path: Path) -> None:
    if not env_path.is_file():
        return
    for raw_line in env_path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, val = line.split("=", 1)
        key = key.strip()
        val = val.strip().strip('"').strip("'")
        if key and key not in os.environ:
            os.environ[key] = val


def normalize_artwork_url(url: str | None) -> str | None:
    if not url:
        return None
    cleaned = url.strip()
    if not cleaned:
        return None
    if cleaned.startswith("http://"):
        cleaned = "https://" + cleaned[len("http://"):]
    match = YTIMG_HQ_RE.match(cleaned)
    if match:
        return f"{match.group(1)}mqdefault.jpg"
    return cleaned


def parse_duration_text(text: str | None) -> int | None:
    if not text:
        return None
    parts = [p.strip() for p in text.strip().split(":")]
    if not parts or not all(p.isdigit() for p in parts):
        return None
    total = 0
    for p in parts:
        total = total * 60 + int(p)
    return total if 1 <= total <= 86400 else None


def parse_server_rs_next_response(track_id: str, external_id: str, data: dict[str, Any]) -> ResolvedTrack | None:
    tracks = data.get("tracks")
    if not isinstance(tracks, list) or not tracks:
        return None
    first = next((t for t in tracks if t.get("videoId") == external_id), tracks[0])
    title = (first.get("title") or "").strip()
    if not title:
        return None
    artists = first.get("artists") or []
    artist_names = [a.get("name", "").strip() for a in artists if isinstance(a, dict) and a.get("name")]
    artist = ", ".join(artist_names) if artist_names else None
    album = (first.get("album") or {}).get("name") if isinstance(first.get("album"), dict) else None
    thumbs = first.get("thumbnails") or []
    thumb_url = thumbs[-1].get("url") if thumbs and isinstance(thumbs[-1], dict) else None
    dur = first.get("duration_seconds") or parse_duration_text(first.get("duration"))
    dur_int = int(dur) if isinstance(dur, (int, float)) and 1 <= int(dur) <= 86400 else None
    desc = first.get("description") if isinstance(first.get("description"), str) else None
    raw_year = first.get("year")
    release_year = int(raw_year) if isinstance(raw_year, int) and 1950 <= raw_year <= 2035 else extract_topic_copyright_year(desc)
    return ResolvedTrack(
        track_id=track_id,
        external_id=external_id,
        title=title,
        artist=artist,
        album=album,
        thumb_url=normalize_artwork_url(thumb_url),
        duration_sec=dur_int,
        source="server-rs",
        release_year=release_year,
        language_tag=infer_language_tag(title, artist),
        content_type=classify_content_type(title, dur_int),
    )


def parse_ytm_next_response(track_id: str, external_id: str, data: dict[str, Any]) -> ResolvedTrack | None:
    tabs = (
        data.get("contents", {})
        .get("singleColumnMusicWatchNextResultsRenderer", {})
        .get("tabbedRenderer", {})
        .get("watchNextTabbedResultsRenderer", {})
        .get("tabs", [])
    )
    if not tabs:
        return None
    panel = (
        tabs[0]
        .get("tabRenderer", {})
        .get("content", {})
        .get("musicQueueRenderer", {})
        .get("content", {})
        .get("playlistPanelRenderer", {})
    )
    contents = panel.get("contents") or []
    if not contents:
        return None
    renderer = None
    for item in contents:
        cand = item.get("playlistPanelVideoRenderer")
        if cand and cand.get("videoId") == external_id:
            renderer = cand
            break
    if renderer is None:
        renderer = contents[0].get("playlistPanelVideoRenderer")
    if not renderer:
        return None

    title = "".join(r.get("text", "") for r in renderer.get("title", {}).get("runs", [])).strip()
    if not title:
        return None
    artist_runs = renderer.get("shortBylineText", {}).get("runs", []) or renderer.get("longBylineText", {}).get("runs", [])
    artist = "".join(r.get("text", "") for r in artist_runs).strip() or None
    length_runs = renderer.get("lengthText", {}).get("runs", [])
    length_text = length_runs[0].get("text") if length_runs else None
    thumbs = renderer.get("thumbnail", {}).get("thumbnails", [])
    thumb_url = thumbs[-1].get("url") if thumbs and isinstance(thumbs[-1], dict) else None

    return ResolvedTrack(
        track_id=track_id,
        external_id=external_id,
        title=title,
        artist=artist,
        album=None,
        thumb_url=normalize_artwork_url(thumb_url),
        duration_sec=parse_duration_text(length_text),
        source="ytm-next",
    )


def fetch_from_server_rs(server_url: str, track_id: str, external_id: str) -> ResolvedTrack | None:
    url = f"{server_url.rstrip('/')}/api/yt/next?videoId={urllib.parse.quote(external_id)}"
    req = urllib.request.Request(url, headers={"Accept": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=4) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        return parse_server_rs_next_response(track_id, external_id, data)
    except Exception:
        return None


def fetch_from_ytm_next(track_id: str, external_id: str, gl: str = "IN") -> ResolvedTrack | None:
    body = json.dumps({
        "context": {
            "client": {
                "clientName": "WEB_REMIX",
                "clientVersion": "1.20240401.01.00",
                "hl": "en",
                "gl": gl,
            }
        },
        "videoId": external_id,
        "playlistId": f"RDAMVM{external_id}",
    }).encode("utf-8")
    req = urllib.request.Request(
        YTM_NEXT_URL,
        data=body,
        headers={"Content-Type": "application/json", "User-Agent": USER_AGENT},
    )
    try:
        with urllib.request.urlopen(req, timeout=8) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        return parse_ytm_next_response(track_id, external_id, data)
    except Exception:
        return None


def fetch_from_oembed(track_id: str, external_id: str) -> ResolvedTrack | None:
    watch_url = urllib.parse.quote(f"https://www.youtube.com/watch?v={external_id}", safe="")
    req = urllib.request.Request(
        f"{OEMBED_URL}?url={watch_url}&format=json",
        headers={"User-Agent": USER_AGENT},
    )
    try:
        with urllib.request.urlopen(req, timeout=6) as resp:
            data = json.loads(resp.read().decode("utf-8"))
        title = (data.get("title") or "").strip()
        if not title:
            return None
        return ResolvedTrack(
            track_id=track_id,
            external_id=external_id,
            title=title,
            artist=(data.get("author_name") or "").strip() or None,
            album=None,
            thumb_url=normalize_artwork_url(data.get("thumbnail_url")),
            duration_sec=None,
            source="oembed",
        )
    except Exception:
        return None


def resolve_track(
    track_id: str,
    external_id: str,
    server_url: str | None,
    server_alive: bool,
    gl: str = "IN",
) -> ResolvedTrack | None:
    if server_alive and server_url:
        hit = fetch_from_server_rs(server_url, track_id, external_id)
        if hit is not None:
            return hit
    hit = fetch_from_ytm_next(track_id, external_id, gl=gl)
    if hit is not None:
        return hit
    return fetch_from_oembed(track_id, external_id)


def supabase_query(project_ref: str, access_token: str, sql: str) -> Any:
    req = urllib.request.Request(
        f"https://api.supabase.com/v1/projects/{project_ref}/database/query",
        data=json.dumps({"query": sql}).encode("utf-8"),
        headers={
            "Authorization": f"Bearer {access_token}",
            "Content-Type": "application/json",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"Supabase HTTP {exc.code}: {body}") from exc


def sql_literal(val: str | None) -> str:
    if val is None:
        return "NULL"
    return "'" + val.replace("'", "''") + "'"


def is_server_alive(server_url: str | None) -> bool:
    if not server_url:
        return False
    try:
        with urllib.request.urlopen(f"{server_url.rstrip('/')}/api/health", timeout=1.5) as resp:
            return resp.status == 200
    except Exception:
        return False


def main() -> int:
    parser = argparse.ArgumentParser(description="Drain catalog_enrichment_queue from residential IP")
    parser.add_argument("--batch-size", type=int, default=50, help="Rows per DB batch (default 50)")
    parser.add_argument("--limit", type=int, default=0, help="Max total rows to process (0 = all)")
    parser.add_argument("--workers", type=int, default=6, help="Concurrent HTTP workers (default 6)")
    parser.add_argument("--server-url", default="http://127.0.0.1:8787", help="Optional local server-rs URL")
    parser.add_argument("--gl", default="IN", help="Region code for YTM /next")
    parser.add_argument("--dry-run", action="store_true", help="Resolve without writing to Supabase")
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parent.parent
    load_env_file(repo_root / ".env.local")
    project_ref = os.environ.get("SUPABASE_PROJECT_REF", "").strip()
    access_token = os.environ.get("SUPABASE_ACCESS_TOKEN", "").strip()
    if not project_ref or not access_token:
        raise SystemExit("SUPABASE_PROJECT_REF and SUPABASE_ACCESS_TOKEN must be set (in env or .env.local)")

    server_alive = is_server_alive(args.server_url)
    print(
        f"[enrich] server-rs ({args.server_url}): {'online' if server_alive else 'offline (direct YTM + oEmbed)'}",
        flush=True,
    )

    counts = supabase_query(
        project_ref,
        access_token,
        """
        SELECT count(*) AS total_queued
        FROM public.catalog_enrichment_queue
        WHERE status = 'queued'
          AND source = 'yt'
          AND external_id ~ '^[A-Za-z0-9_-]{11}$';
        """,
    )
    initial_queued = int((counts[0] if counts else {}).get("total_queued") or 0)
    target_total = min(initial_queued, args.limit) if args.limit > 0 else initial_queued
    print(f"[enrich] queued={initial_queued} target={target_total} batch_size={args.batch_size}", flush=True)

    processed = 0
    succeeded = 0
    failed = 0
    dead_lettered = 0

    while True:
        remaining = args.limit - processed if args.limit > 0 else args.batch_size
        if remaining <= 0:
            break
        fetch_n = min(args.batch_size, remaining)
        rows = supabase_query(
            project_ref,
            access_token,
            f"""
            SELECT track_id, external_id, attempts, max_attempts
            FROM public.catalog_enrichment_queue
            WHERE status = 'queued'
              AND source = 'yt'
              AND external_id ~ '^[A-Za-z0-9_-]{{11}}$'
            ORDER BY attempts ASC, priority DESC, enqueued_at ASC
            LIMIT {fetch_n};
            """,
        )
        if not rows:
            break

        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
            futures = {
                pool.submit(resolve_track, r["track_id"], r["external_id"], args.server_url, server_alive, args.gl): r
                for r in rows
            }
            resolved_batch: list[ResolvedTrack] = []
            failed_rows: list[dict[str, Any]] = []
            for fut in concurrent.futures.as_completed(futures):
                row = futures[fut]
                res = fut.result()
                if res is not None:
                    resolved_batch.append(res)
                else:
                    failed_rows.append(row)

        if args.dry_run:
            for item in resolved_batch[:5]:
                print(f"  [dry-run] {item.external_id} ({item.source}) -> {item.title} | {item.artist} | {item.duration_sec}s")
            processed += len(rows)
            succeeded += len(resolved_batch)
            failed += len(failed_rows)
            if args.limit > 0 and processed >= args.limit:
                break
            continue

        statements: list[str] = []
        for item in resolved_batch:
            dur_sql = str(item.duration_sec) if item.duration_sec is not None else "NULL"
            year_sql = str(item.release_year) if item.release_year is not None else "NULL"
            pop_sql = str(item.popularity_log_tier) if item.popularity_log_tier is not None else "NULL"
            tier_bump = 3 if item.release_year is not None else 2
            statements.append(
                f"PERFORM public.upsert_track_index_v5("
                f"p_track_id => {sql_literal(item.external_id)}, "
                f"p_title => {sql_literal(item.title)}, "
                f"p_artist => {sql_literal(item.artist)}, "
                f"p_album => {sql_literal(item.album)}, "
                f"p_thumb_url => {sql_literal(item.thumb_url)}, "
                f"p_duration_sec => {dur_sql}, "
                f"p_tier => 2::SMALLINT);"
            )
            statements.append(
                f"UPDATE public.track_index "
                f"SET release_year = COALESCE(release_year, {year_sql}), "
                f"language_tag = COALESCE(language_tag, {sql_literal(item.language_tag)}), "
                f"content_type = {sql_literal(item.content_type)}, "
                f"popularity_log_tier = COALESCE(popularity_log_tier, {pop_sql}), "
                f"meta_tier = GREATEST(meta_tier, {tier_bump}::SMALLINT) "
                f"WHERE external_id = {sql_literal(item.external_id)};"
            )
            statements.append(
                f"DELETE FROM public.catalog_enrichment_queue "
                f"WHERE track_id = {sql_literal(item.track_id)};"
            )

        for row in failed_rows:
            next_attempts = int(row.get("attempts") or 0) + 1
            max_attempts = int(row.get("max_attempts") or 3)
            new_status = "dead_letter" if next_attempts >= max_attempts else "queued"
            if new_status == "dead_letter":
                dead_lettered += 1
            statements.append(
                f"UPDATE public.catalog_enrichment_queue "
                f"SET attempts = {next_attempts}, status = '{new_status}', "
                f"last_error_code = 'UNRESOLVABLE', updated_at = now() "
                f"WHERE track_id = {sql_literal(row['track_id'])};"
            )

        if statements:
            supabase_query(project_ref, access_token, "DO $$\nBEGIN\n" + "\n".join(statements) + "\nEND $$;")

        processed += len(rows)
        succeeded += len(resolved_batch)
        failed += len(failed_rows)
        left = max(0, target_total - processed)
        pct = (processed * 100.0 / target_total) if target_total > 0 else 100.0
        print(
            f"[enrich] {processed}/{target_total} ({pct:.1f}%) | left={left} | "
            f"batch_ok={len(resolved_batch)} batch_miss={len(failed_rows)} | "
            f"total_ok={succeeded} dead_letter={dead_lettered}",
            flush=True,
        )
        time.sleep(0.25)

    print(
        f"[enrich] finished: processed={processed} succeeded={succeeded} failed={failed} dead_letter={dead_lettered}",
        flush=True,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
