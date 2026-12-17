from __future__ import annotations

import asyncio
import gzip
import hashlib
import logging
from pathlib import Path
import zlib

import httpx
import msgspec

from .config import BlendEngineConfig
from .models import TasteCapsuleV1, TasteHeadRow

log = logging.getLogger(__name__)
_decoder = msgspec.json.Decoder(TasteCapsuleV1)


def _cache_filename(user_id: str, sha256_hex: str) -> str:
    return f"{user_id}_{sha256_hex}.json.gz"


def _decompress_and_verify(gz_bytes: bytes, expected_sha256: str) -> TasteCapsuleV1 | None:
    try:
        raw_json = gzip.decompress(gz_bytes)
    except (OSError, EOFError, zlib.error):
        raw_json = gz_bytes
    actual_sha = hashlib.sha256(raw_json).hexdigest()
    if actual_sha != expected_sha256:
        return None
    try:
        return _decoder.decode(raw_json)
    except msgspec.DecodeError:
        return None


async def sync_capsules_delta(
    heads: list[TasteHeadRow],
    config: BlendEngineConfig,
) -> dict[str, TasteCapsuleV1]:
    config.capsule_cache_dir.mkdir(parents=True, exist_ok=True)
    expected_files: dict[str, str] = {h.user_id: _cache_filename(h.user_id, h.capsule_sha256) for h in heads}

    # Garbage-collect stale cached blobs for users whose head moved.
    for path in config.capsule_cache_dir.glob("*.json.gz"):
        uid = path.name.split("_", 1)[0]
        if expected_files.get(uid) != path.name:
            path.unlink(missing_ok=True)

    capsules: dict[str, TasteCapsuleV1] = {}
    to_download: list[TasteHeadRow] = []

    for head in heads:
        cached_path = config.capsule_cache_dir / expected_files[head.user_id]
        if cached_path.exists():
            parsed = _decompress_and_verify(cached_path.read_bytes(), head.capsule_sha256)
            if parsed is not None:
                capsules[head.user_id] = parsed
                continue
            cached_path.unlink(missing_ok=True)
        to_download.append(head)

    if not to_download:
        return capsules

    sem = asyncio.Semaphore(16)
    headers = {
        "Authorization": f"Bearer {config.service_role_key}",
        "apikey": config.service_role_key,
    }
    async with httpx.AsyncClient(timeout=15.0, headers=headers) as client:
        async def _fetch_one(head: TasteHeadRow) -> tuple[str, TasteCapsuleV1 | None]:
            url = f"{config.supabase_url}/storage/v1/object/taste-capsules/{head.storage_path.lstrip('/')}"
            async with sem:
                try:
                    resp = await client.get(url)
                    if resp.status_code != 200:
                        log.warning("Capsule fetch %s returned HTTP %s", head.user_id, resp.status_code)
                        return head.user_id, None
                    parsed = _decompress_and_verify(resp.content, head.capsule_sha256)
                    if parsed is None:
                        log.warning("Capsule SHA-256/JSON mismatch for user %s", head.user_id)
                        return head.user_id, None
                    target = config.capsule_cache_dir / expected_files[head.user_id]
                    tmp = target.with_suffix(".tmp")
                    try:
                        tmp.write_bytes(resp.content)
                        tmp.replace(target)
                    finally:
                        tmp.unlink(missing_ok=True)
                    return head.user_id, parsed
                except httpx.HTTPError as exc:
                    log.warning("Capsule fetch error for %s: %s", head.user_id, exc)
                    return head.user_id, None

        results = await asyncio.gather(*(_fetch_one(h) for h in to_download))
        for uid, cap in results:
            if cap is not None:
                capsules[uid] = cap

    return capsules


async def upload_model_bundle(bundle_bytes: bytes, config: BlendEngineConfig) -> None:
    url = f"{config.supabase_url}/storage/v1/object/ml-artifacts/latest/model_bundle_v1.tar.zst"
    headers = {
        "Authorization": f"Bearer {config.service_role_key}",
        "apikey": config.service_role_key,
        "x-upsert": "true",
        "Content-Type": "application/octet-stream",
    }
    async with httpx.AsyncClient(timeout=30.0) as client:
        resp = await client.post(url, content=bundle_bytes, headers=headers)
        if resp.status_code >= 300:
            log.warning("ml-artifacts upload returned HTTP %s: %s", resp.status_code, resp.text[:200])
