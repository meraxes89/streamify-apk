#!/usr/bin/env python3
"""Anonymous Apple Music probe: no account cookie, no login.

Scrapes the public web-player JWT from music.apple.com, talks to the
catalog API, and hunts for the playback asset path. Everything is written
under out/ so a failed attempt can be inspected afterwards.
"""

import argparse
import base64
import json
import re
import sys
import time
from pathlib import Path
from urllib.parse import urljoin

import requests

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "out"
OUT.mkdir(exist_ok=True)

HOME = "https://music.apple.com"
STORE = "us"
UA_WEB = (
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
    "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"
)
UA_FF = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10.15; rv:152.0) Gecko/20100101 Firefox/152.0"

JWT_RE = re.compile(r"eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+")
INDEX_JS_RE = re.compile(r"/assets/index~[^/\"']+\.js")


def ts():
    return time.strftime("%Y-%m-%d %H:%M:%S")


def log(msg):
    line = f"[{ts()}] {msg}"
    print(line)
    with open(OUT / "probe.log", "a") as f:
        f.write(line + "\n")


def session(ua=UA_FF):
    s = requests.Session()
    s.headers.update(
        {
            "User-Agent": ua,
            "Accept-Language": "en-US,en;q=0.9",
        }
    )
    return s


def jwt_payload(token):
    part = token.split(".")[1]
    part += "=" * (-len(part) % 4)
    return json.loads(base64.urlsafe_b64decode(part))


def fetch_bundle(s):
    home = s.get(HOME, timeout=30).text
    (OUT / "home.html").write_text(home)
    m = INDEX_JS_RE.search(home)
    if not m:
        log("FAILED token: no /assets/index~*.js in home page")
        sys.exit(1)
    bundle_url = urljoin(HOME, m.group(0))
    log(f"bundle url: {bundle_url}")
    bundle = s.get(bundle_url, timeout=60).text
    (OUT / "bundle.js").write_text(bundle)
    log(f"bundle bytes: {len(bundle)}")
    return bundle_url, bundle


def get_token(s):
    _, bundle = fetch_bundle(s)
    candidates = []
    for tok in JWT_RE.findall(bundle):
        try:
            payload = jwt_payload(tok)
        except Exception:
            continue
        candidates.append((tok, payload))
    web_play = [c for c in candidates if c[1].get("iss") == "AMPWebPlay"]
    log(f"JWT candidates: {len(candidates)}, AMPWebPlay: {len(web_play)}")
    for _, payload in candidates:
        log(
            "  iss=%s exp=%s roots=%s"
            % (payload.get("iss"), payload.get("exp"), payload.get("rootCorrelationId", "")[:12])
        )
    if not web_play:
        log("FAILED token: no AMPWebPlay JWT in bundle")
        sys.exit(1)
    tok, payload = web_play[0]
    log(f"OK token: iss={payload.get('iss')} exp={payload.get('exp')} len={len(tok)}")
    (OUT / "token.txt").write_text(tok)
    return tok


def api(s, token, path, params=None, host="amp-api-edge.music.apple.com"):
    url = f"https://{host}{path}"
    headers = {
        "Authorization": f"Bearer {token}",
        "Origin": HOME,
        "Referer": HOME + "/",
        "Accept": "application/json",
    }
    r = s.get(url, params=params or {}, headers=headers, timeout=30)
    log(f"GET {r.url} -> {r.status_code} ({len(r.content)} bytes)")
    return r


def save_json(name, obj):
    p = OUT / name
    p.write_text(json.dumps(obj, indent=2, ensure_ascii=False))
    return p


def cmd_token(args):
    s = session()
    get_token(s)


def cmd_search(args):
    s = session()
    token = get_token(s)
    r = api(
        s,
        token,
        f"/v1/catalog/{STORE}/search",
        {
            "term": args.term,
            "types": "songs,albums",
            "platform": "web",
            "l": "en-US",
            "limit": 10,
        },
    )
    r.raise_for_status()
    save_json("search.json", r.json())


def cmd_song(args):
    s = session()
    token = get_token(s)
    r = api(
        s,
        token,
        f"/v1/catalog/{STORE}/songs/{args.id}",
        {"platform": "web", "l": "en-US"},
    )
    r.raise_for_status()
    data = r.json()
    save_json(f"song-{args.id}.json", data)
    attrs = data["data"][0]["attributes"]
    log(f"song: {attrs.get('artistName')} - {attrs.get('name')} ({attrs.get('durationInMillis')} ms)")
    log(f"playParams: {json.dumps(attrs.get('playParams'))}")
    for i, prev in enumerate(attrs.get("previews") or []):
        log(f"preview[{i}]: {prev.get('url')}")


def cmd_album(args):
    s = session()
    token = get_token(s)
    r = api(
        s,
        token,
        f"/v1/catalog/{STORE}/albums/{args.id}",
        {"platform": "web", "l": "en-US", "include": "tracks"},
    )
    r.raise_for_status()
    data = r.json()
    save_json(f"album-{args.id}.json", data)
    attrs = data["data"][0]["attributes"]
    log(f"album: {attrs.get('artistName')} - {attrs.get('name')} ({attrs.get('trackCount')} tracks)")


def cmd_preview(args):
    s = session()
    token = get_token(s)
    r = api(
        s,
        token,
        f"/v1/catalog/{STORE}/songs/{args.id}",
        {"platform": "web", "l": "en-US"},
    )
    r.raise_for_status()
    previews = r.json()["data"][0]["attributes"].get("previews") or []
    if not previews:
        log("FAILED preview: song has no previews")
        return
    url = previews[0]["url"]
    p = s.get(url, timeout=60)
    log(f"GET preview {url} -> {p.status_code} ({len(p.content)} bytes) {p.headers.get('Content-Type')}")
    p.raise_for_status()
    dest = OUT / "preview.m4a"
    dest.write_bytes(p.content)
    log(f"saved {dest} ({len(p.content)} bytes)")
    with open(dest, "rb") as f:
        head = f.read(32)
    log(f"first bytes: {head!r}")


def cmd_bundle_scan(args):
    s = session()
    fetch_bundle(s)
    bundle = (OUT / "bundle.js").read_text()
    patterns = [
        r"[MZPlay]{4,}[A-Za-z./]*",
        r"[a-z0-9.-]*itunes\.apple\.com",
        r"[a-z0-9.-]*music\.apple\.com",
        r"[a-z0-9.-]*\.m3u8",
        r"widevine",
        r"fairplay",
        r"FairPlay",
        r"Widevine",
        r"playback[A-Za-z/_-]*",
        r"webPlayback[A-Za-z/_-]*",
        r"/v1/[A-Za-z0-9/_{}-]*play[A-Za-z0-9/_{}-]*",
    ]
    found = {}
    for pat in patterns:
        hits = sorted(set(re.findall(pat, bundle)))
        found[pat] = hits[:60]
        log(f"scan {pat}: {len(hits)} unique")
    save_json("bundle-scan.json", found)


def mp4_boxes(data, start=0, end=None, depth=0, found=None):
    """Walk ISO-BMFF boxes; return [(path, type, offset, size)] and detect DRM boxes."""
    if found is None:
        found = []
    end = len(data) if end is None else end
    pos = start
    container = {b"moov", b"trak", b"mdia", b"minf", b"stbl", b"dinf", b"sinf", b"schi"}
    while pos + 8 <= end:
        size = int.from_bytes(data[pos : pos + 4], "big")
        typ = data[pos + 4 : pos + 8]
        hdr = 8
        if size == 1:
            size = int.from_bytes(data[pos + 8 : pos + 16], "big")
            hdr = 16
        elif size == 0:
            size = end - pos
        if size < hdr or pos + size > end:
            break
        found.append((depth, typ.decode("latin-1"), pos, size))
        body = pos + hdr
        if typ in container:
            mp4_boxes(data, body, pos + size, depth + 1, found)
        elif typ == b"stsd":
            # sample entries: 4 version/flags + 4 entry count, then entries
            p = body + 8
            while p + 8 <= pos + size:
                esize = int.from_bytes(data[p : p + 4], "big")
                etyp = data[p + 4 : p + 8]
                if esize < 8 or p + esize > pos + size:
                    break
                found.append((depth + 1, etyp.decode("latin-1"), p, esize))
                if etyp in (b"enca", b"encv", b"drms", b"drmi"):
                    mp4_boxes(data, p + 8 + 78, p + esize, depth + 2, found)
                p += esize
        pos += size
    return found


def cmd_inspect(args):
    data = Path(args.file).read_bytes()
    boxes = mp4_boxes(data)
    for depth, typ, off, size in boxes:
        if depth <= 3 or typ in ("sinf", "schm", "schi", "tenc", "pssh", "enca", "encv", "drms", "drmi", "mvhd", "mdhd"):
            log(f"{'  ' * depth}{typ} @{off} size={size}")
    drm = [b for b in boxes if b[1] in ("sinf", "schm", "tenc", "pssh", "enca", "encv", "drms", "drmi")]
    log(f"DRM-ish boxes: {[b[1] for b in drm] or 'none'}")
    if b"mvhd" in [b[1].encode() for b in boxes]:
        for depth, typ, off, size in boxes:
            if typ == "mvhd":
                ver = data[off + 8]
                if ver == 0:
                    timescale = int.from_bytes(data[off + 20 : off + 24], "big")
                    duration = int.from_bytes(data[off + 24 : off + 28], "big")
                else:
                    timescale = int.from_bytes(data[off + 28 : off + 32], "big")
                    duration = int.from_bytes(data[off + 32 : off + 40], "big")
                log(f"mvhd: timescale={timescale} duration={duration} => {duration / timescale:.2f}s")
                break
    schm = data.find(b"schm")
    if schm >= 0:
        log(f"schm scheme bytes: {data[schm + 8 : schm + 20]!r}")


def cmd_playback(args):
    s = session()
    token = get_token(s)
    sid = args.id
    attempts = []

    def attempt(label, method, url, **kw):
        try:
            r = s.request(method, url, timeout=30, **kw)
        except Exception as e:
            log(f"[{label}] FAILED {method} {url}: {e}")
            attempts.append({"label": label, "method": method, "url": url, "error": str(e)})
            return None
        body = r.content[:400]
        log(f"[{label}] {method} {url} -> {r.status_code} ({len(r.content)} bytes) {body[:160]!r}")
        attempts.append(
            {
                "label": label,
                "method": method,
                "url": url,
                "status": r.status_code,
                "bytes": len(r.content),
                "body": body.decode("utf-8", "replace"),
            }
        )
        return r

    h = {
        "Authorization": f"Bearer {token}",
        "Origin": HOME,
        "Referer": HOME + "/",
        "Accept": "application/json",
    }
    attempt("edge-song-extend-asset", "GET", f"https://amp-api-edge.music.apple.com/v1/catalog/{STORE}/songs/{sid}", params={"platform": "web", "l": "en-US", "extend": "extendedAssetUrls"}, headers=h)
    attempt("edge-playback", "GET", f"https://amp-api-edge.music.apple.com/v1/catalog/{STORE}/songs/{sid}/playback", params={"platform": "web", "l": "en-US"}, headers=h)
    attempt("amp-playback", "GET", f"https://amp-api.music.apple.com/v1/catalog/{STORE}/songs/{sid}/playback", params={"platform": "web", "l": "en-US"}, headers=h)
    attempt("edge-me-playback", "POST", "https://amp-api-edge.music.apple.com/v1/me/playback", headers=h, json={"salableAdamIds": [sid]})
    attempt("mzplay-webPlayback", "POST", "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/webPlayback", headers={"Content-Type": "application/json", "User-Agent": UA_WEB}, json={"salableAdamIds": [sid]})
    attempt("mzplay-acquireLicense", "POST", "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/acquireWebPlaybackLicense", headers={"Content-Type": "application/json", "User-Agent": UA_WEB}, json={"challenge": "AAAA", "key-system": "com.apple.fps"})
    save_json("playback-probe.json", attempts)


def extended_assets(s, token, sid):
    r = api(
        s,
        token,
        f"/v1/catalog/{STORE}/songs/{sid}",
        {"platform": "web", "l": "en-US", "extend": "extendedAssetUrls"},
    )
    r.raise_for_status()
    data = r.json()
    save_json(f"assets-{sid}.json", data)
    return data["data"][0]["attributes"].get("extendedAssetUrls") or {}


def cmd_assets(args):
    s = session()
    token = get_token(s)
    urls = extended_assets(s, token, args.id)
    log(f"asset keys: {sorted(urls)}")
    for key, url in urls.items():
        if ".m3u8" in url:
            p = s.get(url, timeout=30)
            log(f"[{key}] m3u8 -> {p.status_code} ({len(p.content)} bytes)")
            if p.ok:
                text = p.text
                (OUT / f"hls-{key}.m3u8").write_text(text)
                for line in text.splitlines():
                    if line.startswith(("#EXT-X-KEY", "#EXT-X-MAP", "#EXT-X-STREAM-INF", "#EXT-X-MEDIA")):
                        log(f"  {line}")
                variants = [l for l in text.splitlines() if l and not l.startswith("#")]
                if variants:
                    vurl = urljoin(url, variants[0])
                    v = s.get(vurl, timeout=30)
                    log(f"  variant[0] -> {v.status_code} ({len(v.content)} bytes) {vurl.split('?')[0]}")
                    (OUT / f"hls-{key}-variant.m3u8").write_text(v.text)
                    for line in v.text.splitlines():
                        if line.startswith(("#EXT-X-KEY", "#EXT-X-MAP", "#EXT-X-STREAM-INF")):
                            log(f"    {line}")
                    segs = [l for l in v.text.splitlines() if l and not l.startswith("#")]
                    if segs:
                        surl = urljoin(vurl, segs[0])
                        sg = s.get(surl, timeout=30)
                        log(f"    segment[0] -> {sg.status_code} ({len(sg.content)} bytes)")
                        (OUT / f"segment-{key}.bin").write_bytes(sg.content[:65536])
        else:
            h = s.get(url, headers={"Range": "bytes=0-65535"}, timeout=30, stream=True)
            body = h.raw.read(65536, decode_content=True) if h.ok else b""
            h.close()
            log(f"[{key}] asset -> {h.status_code} {h.headers.get('Content-Type')} range-len={len(body)}")
            if body:
                dest = OUT / f"asset-{key}.bin"
                dest.write_bytes(body)
                boxes = mp4_boxes(body)
                interesting = [b[1] for b in boxes if b[1] in ("drms", "drma", "sinf", "schm", "pssh", "enca", "encv", "mp4a", "alac")]
                log(f"  boxes: {interesting} mvhd={'mvhd' in [b[1] for b in boxes]}")


def cmd_hls(args):
    s = session()
    token = get_token(s)
    urls = extended_assets(s, token, args.id)
    master_url = urls.get("enhancedHls")
    if not master_url:
        log("FAILED hls: no enhancedHls asset")
        return
    master = s.get(master_url, timeout=30)
    log(f"master m3u8 -> {master.status_code} ({len(master.content)} bytes)")
    master.raise_for_status()
    (OUT / "hls-master.m3u8").write_text(master.text)
    variants = [l for l in master.text.splitlines() if l and not l.startswith("#")]
    log(f"variants: {len(variants)}")
    for i, rel in enumerate(variants):
        vurl = urljoin(master_url, rel)
        v = s.get(vurl, timeout=30)
        log(f"variant[{i}] -> {v.status_code} ({len(v.content)} bytes) {vurl.split('/')[-1]}")
        if not v.ok:
            continue
        (OUT / f"hls-variant-{i}.m3u8").write_text(v.text)
        for line in v.text.splitlines():
            if line.startswith(("#EXT-X-KEY", "#EXT-X-MAP")):
                log(f"  {line}")
        map_line = next((l for l in v.text.splitlines() if l.startswith("#EXT-X-MAP")), None)
        if i == 0 and map_line:
            uri = re.search(r'URI="([^"]+)"', map_line).group(1)
            br = re.search(r'BYTERANGE="(\d+)@(\d+)"', map_line)
            n, off = int(br.group(1)), int(br.group(2))
            m = s.get(urljoin(vurl, uri), headers={"Range": f"bytes={off}-{off + n - 1}"}, timeout=30)
            log(f"init map -> {m.status_code} ({len(m.content)} bytes)")
            if m.ok:
                (OUT / "init-map.mp4").write_bytes(m.content)
                boxes = mp4_boxes(m.content)
                log(f"init boxes: {[(d, t) for d, t, o, sz in boxes if t in ('enca', 'sinf', 'schm', 'schi', 'pssh', 'tenc', 'mp4a', 'alac')]}")
                schm = m.content.find(b"schm")
                if schm >= 0:
                    log(f"schm scheme: {m.content[schm + 8 : schm + 12]!r}")
        seg = next((l for l in v.text.splitlines() if l and not l.startswith("#")), None)
        if i == 0 and seg:
            sg = s.get(urljoin(vurl, seg), timeout=60)
            log(f"segment[0] -> {sg.status_code} ({len(sg.content)} bytes)")


def cmd_license(args):
    s = session(UA_WEB)
    token = get_token(s)
    extended_assets(s, token, args.id)  # keeps the asset JSON with the run
    skd = "skd://itunes.apple.com/p000000000/c0"
    vfile = OUT / "hls-variant-0.m3u8"
    if vfile.exists():
        m = re.search(r'URI="(skd://[^"]+)"', vfile.read_text())
        if m:
            skd = m.group(1)
    log(f"using skd uri: {skd}")
    body = {
        "challenge": "AAAA",
        "key-system": "com.apple.fps",
        "uri": skd,
        "adamId": args.id,
        "isLibrary": False,
        "user-initiated": True,
    }
    r = s.post(
        "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/acquireWebPlaybackLicense",
        json=body,
        timeout=30,
    )
    log(f"license POST -> {r.status_code} ({len(r.content)} bytes) {r.content[:300]!r}")
    (OUT / "license-response.txt").write_text(f"{r.status_code}\n{r.text}")
    for path in ("fpsCertificate", "certificate"):
        for method in ("GET", "POST"):
            x = s.request(method, f"https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/{path}", timeout=30)
            log(f"{path} {method} -> {x.status_code} ({len(x.content)} bytes)")


def cmd_page(args):
    s = session()
    url = args.url
    r = s.get(url, timeout=30)
    log(f"GET {url} -> {r.status_code} ({len(r.content)} bytes)")
    (OUT / "page.html").write_text(r.text)
    m = re.search(
        r'<script[^>]*id="serialized-server-data"[^>]*>(.*?)</script>', r.text, re.S
    )
    if not m:
        log("FAILED page: no serialized-server-data")
        return
    try:
        data = json.loads(m.group(1))
    except Exception as e:
        log(f"FAILED page: serialized-server-data is not JSON: {e}")
        return
    save_json("page-server-data.json", data)
    log("OK page: serialized-server-data saved")


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("token")
    p.set_defaults(fn=cmd_token)

    p = sub.add_parser("search")
    p.add_argument("term")
    p.set_defaults(fn=cmd_search)

    p = sub.add_parser("song")
    p.add_argument("id")
    p.set_defaults(fn=cmd_song)

    p = sub.add_parser("album")
    p.add_argument("id")
    p.set_defaults(fn=cmd_album)

    p = sub.add_parser("preview")
    p.add_argument("id")
    p.set_defaults(fn=cmd_preview)

    p = sub.add_parser("bundle-scan")
    p.set_defaults(fn=cmd_bundle_scan)

    p = sub.add_parser("inspect")
    p.add_argument("file")
    p.set_defaults(fn=cmd_inspect)

    p = sub.add_parser("playback")
    p.add_argument("id")
    p.set_defaults(fn=cmd_playback)

    p = sub.add_parser("assets")
    p.add_argument("id")
    p.set_defaults(fn=cmd_assets)

    p = sub.add_parser("hls")
    p.add_argument("id")
    p.set_defaults(fn=cmd_hls)

    p = sub.add_parser("license")
    p.add_argument("id")
    p.set_defaults(fn=cmd_license)

    p = sub.add_parser("page")
    p.add_argument("url")
    p.set_defaults(fn=cmd_page)

    args = ap.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
