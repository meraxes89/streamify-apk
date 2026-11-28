/**
 * YouTubeMusicTimedLyricsProvider - tokenless YTM ATV timed-lyrics vector.
 *
 * Speaks the YouTube Music internal innertube API with the PUBLIC Android
 * Music client key (clientName 21, clientVersion 7.21.50) - no token, no auth.
 *
 *   POST https://music.youtube.com/youtubei/v1/search   (song candidates)
 *   POST https://music.youtube.com/youtubei/v1/next    (MPLYt_* browseId)
 *   POST https://music.youtube.com/youtubei/v1/browse  (timedLyricsData)
 *
 * Ground truth lane: YTM ATV timed lyrics are timed to the actual audio
 * stream (0.00 s drift) - the same standard the guest stream vector holds for
 * audio. Anonymous + tokenless. Returns LRC text (`[mm:ss.xx] lyric`).
 */

const DEFAULT_API_KEY = 'AIzaSyC1xlRQImGslL28Q8HqTqD_o-w-r2Q_Z4';
const DEFAULT_UA = 'com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14)';
const SEARCH_PARAMS_SONGS_ATV = 'EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D';

function cleanTitle(rawTitle) {
  if (!rawTitle) return '';
  let title = String(rawTitle);
  const delimiters = [' – ', ' — ', ' - ', ' // ', ' | '];
  for (const delim of delimiters) {
    if (title.includes(delim)) {
      const parts = title.split(delim);
      if (parts.length === 2) title = parts[0].trim();
    }
  }
  const noiseRegex = /\((?:official|audio|video|remastered|remaster|radio edit|edit|deluxe|version|feat\.|feat|ft\.|with|bonus|live|acoustic|anniversary|lyrics|lyric video|hd|4k|mv|topic|vevo).*?\)|\[.*?\]/gi;
  title = title.replace(noiseRegex, '').trim();
  return title;
}

function cleanArtist(rawArtist) {
  if (!rawArtist) return '';
  let artist = String(rawArtist)
    .replace(/(\s*-\s*Topic|\s*VEVO|\s*Official)/gi, '')
    .replace(/(feat\.|ft\.).*/gi, '')
    .split(',')[0]
    .trim();
  return artist || String(rawArtist).trim();
}

export class YouTubeMusicTimedLyricsProvider {
  constructor({ fetchImpl = fetch, apiKey = DEFAULT_API_KEY, userAgent = DEFAULT_UA, timeoutMs = 4000 } = {}) {
    this.fetchImpl = fetchImpl;
    this.apiKey = apiKey;
    this.userAgent = userAgent;
    this.timeoutMs = timeoutMs;
  }

  async _post(endpoint, payload) {
    const res = await this.fetchImpl(`${endpoint}?key=${this.apiKey}&prettyPrint=false`, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        'user-agent': this.userAgent,
        'x-youtube-client-name': '21',
        'x-youtube-client-version': '7.21.50'
      },
      body: JSON.stringify(payload)
    });
    if (!res.ok) return null;
    return res.json();
  }

  async _findTimedLyrics(videoId, expectedTitle) {
    const next = await this._post('https://music.youtube.com/youtubei/v1/next', {
      context: { client: { clientName: 'ANDROID_MUSIC', clientVersion: '7.21.50', androidSdkVersion: 34, hl: 'en', gl: 'US' } },
      videoId,
      isAudioOnly: true
    });
    if (!next) return null;

    let lyricBrowseId = null;
    const tabs = next?.contents?.singleColumnMusicWatchNextResultsRenderer?.tabbedRenderer?.watchNextTabbedResultsRenderer?.tabs
      || next?.contents?.twoColumnBrowseResultsRenderer?.tabs;
    if (Array.isArray(tabs)) {
      for (const tab of tabs) {
        const tr = tab?.tabRenderer;
        const endpoint = tr?.endpoint;
        const browseId = endpoint?.browseEndpoint?.browseId || endpoint?.browseId;
        const title = tr?.title;
        const isLyricTab = (typeof title === 'string' && title.toUpperCase().includes('LYRIC')) || (typeof browseId === 'string' && browseId.startsWith('MPLYt_'));
        if (isLyricTab) { lyricBrowseId = browseId; break; }
      }
    }
    if (!lyricBrowseId) return null;

    const browse = await this._post('https://music.youtube.com/youtubei/v1/browse', { context: { client: { clientName: 'ANDROID_MUSIC', clientVersion: '7.21.50', androidSdkVersion: 34, hl: 'en', gl: 'US' } }, browseId: lyricBrowseId });
    const timedData = findKey(browse, 'timedLyricsData');
    if (!Array.isArray(timedData) || timedData.length === 0) return null;

    const lines = [];
    for (const item of timedData) {
      const cue = item?.cueRange;
      const startMsStr = cue?.startTimeMilliseconds;
      const startMs = typeof startMsStr === 'string' ? Number(startMsStr) || 0 : Number(startMsStr) || 0;
      const text = item?.lyricLine;
      if (typeof text !== 'string') continue;
      const cleanedText = String(text).trim().replace(/"+$/g, '').trim();
      // Drop YTM placeholder cues (bare music symbols like ♪).
      if (!cleanedText || /^[\s♪♫♬]+$/u.test(cleanedText)) continue;
      const mm = Math.floor(startMs / 60000);
      const ss = Math.floor((startMs % 60000) / 1000);
      const xx = Math.floor((startMs % 1000) / 10);
      lines.push(`[${String(mm).padStart(2, '0')}:${String(ss).padStart(2, '0')}.${String(xx).padStart(2, '0')}]${cleanedText}`);
    }
    const lrc = lines.join('\n').trim();
    return lrc || null;
  }

  async getTimedLyrics({ title, artist, videoId = null, durationSeconds = null } = {}) {
    const safeTitle = cleanTitle(title);
    if (!safeTitle) return null;

    // Pass 1: single search sweep, ranked candidates.
    const query = `${safeTitle} ${cleanArtist(artist)}`.trim();
    const safeArtist = cleanArtist(artist);
    const tried = new Set();

    // Explicit videoId: try it directly, no search.
    if (videoId) {
      const lrc = await this._findTimedLyrics(videoId, safeTitle);
      return lrc || null;
    }

    const first = await this._searchCandidates(query, safeTitle, safeArtist, durationSeconds);

    const lrc1 = await this._tryCandidates(first, safeTitle, tried, 5);
    if (lrc1) return lrc1;

    // Pass 2: upstream search is non-deterministic - retry & merge, try remaining.
    const second = await this._searchCandidates(query, safeTitle, safeArtist, durationSeconds);
    const merged = this._mergeCandidates(first, second);
    const remaining = merged.filter((c) => !tried.has(c.vid));
    const lrc2 = await this._tryCandidates(remaining, safeTitle, tried, 5);
    return lrc2 || null;
  }

  async _searchCandidates(query, safeTitle, safeArtist, durationSeconds) {
    const search = await this._post('https://music.youtube.com/youtubei/v1/search', {
      context: { client: { clientName: 'ANDROID_MUSIC', clientVersion: '7.21.50', androidSdkVersion: 34, hl: 'en', gl: 'US' } },
      query,
      params: SEARCH_PARAMS_SONGS_ATV
    });
    return this._rankCandidates(this._collectCandidates(search), safeTitle, safeArtist, durationSeconds);
  }

  async _tryCandidates(candidates, safeTitle, tried, max) {
    let n = 0;
    for (const cand of candidates) {
      if (n >= max) break;
      const vid = typeof cand === 'string' ? cand : cand.vid;
      if (!vid || tried.has(vid)) continue;
      tried.add(vid); n++;
      const lrc = await this._findTimedLyrics(vid, safeTitle);
      if (lrc) return lrc;
    }
    return null;
  }

  _mergeCandidates(a, b) {
    const seen = new Set(); const out = [];
    for (const c of [...(a || []), ...(b || [])]) { if (!seen.has(c.vid)) { seen.add(c.vid); out.push(c); } }
    return out;
  }

  /**
   * Collects song candidates from every shape the ATV search returns:
   * musicCardShelfRenderer, musicShelfRenderer (musicResponsiveListItemRenderer
   * OR musicTwoColumnItemRenderer), plus a full-JSON "videoId" regex sweep.
   * Shelf + sweep are MERGED (a track with timed lyrics can sit anywhere).
   */
  _collectCandidates(search) {
    const out = [];
    const seen = new Set();
    const add = (vid, meta = {}) => {
      if (typeof vid !== 'string' || !/^[a-zA-Z0-9_-]{11}$/.test(vid) || seen.has(vid)) return;
      seen.add(vid);
      out.push({ vid, titleText: meta.titleText ?? null, artistText: meta.artistText ?? null, durationMs: meta.durationMs ?? null, source: meta.source ?? 'shelf' });
    };

    // Top card.
    const top = findKey(search, 'musicCardShelfRenderer');
    if (top) add(top?.onTap?.watchEndpoint?.videoId, { source: 'topCard' });

    // Shelf items.
    const shelf = findKey(search, 'musicShelfRenderer');
    if (Array.isArray(shelf?.contents)) {
      for (const item of shelf.contents) {
        const renderer = item?.musicResponsiveListItemRenderer || item?.musicTwoColumnItemRenderer;
        const vid = renderer?.playlistItemData?.videoId
          || renderer?.navigationEndpoint?.watchEndpoint?.videoId
          || renderer?.doubleTapEndpoint?.watchEndpoint?.videoId;
        const titleText = runsText(renderer?.title);
        const sub = runsText(renderer?.subtitle);
        const artistText = renderer?.playlistItemData?.artists?.map?.((a) => a?.name).filter(Boolean).join(', ') || sub;
        const durationMs = parseDurationMs(sub) ?? renderer?.playlistItemData?.durationMs ?? null;
        add(vid, { titleText, artistText, durationMs, source: 'shelf' });
      }
    }

    // Full-JSON regex sweep (merged, not only when shelf is empty).
    const text = JSON.stringify(search || {});
    const re = /"videoId"\s*:\s*"([a-zA-Z0-9_-]{11})"/g;
    let m;
    while ((m = re.exec(text))) add(m[1], { source: 'sweep' });

    return out;
  }

  /** Ranks candidates: title match + artist match + duration proximity + shelf metadata, stable. */
  _rankCandidates(candidates, safeTitle, safeArtist, durationSeconds) {
    const titleN = norm(safeTitle);
    const artistN = norm(safeArtist);
    const targetMs = durationSeconds ? durationSeconds * 1000 : null;
    const scored = candidates.map((c, idx) => {
      let score = 0;
      const t = norm(c.titleText || '');
      const a = norm(c.artistText || '');
      if (titleN && t && (t.includes(titleN) || titleN.includes(t))) score += 3;
      if (artistN && a && a.includes(artistN)) score += 2;
      if (targetMs != null && c.durationMs != null && Math.abs(c.durationMs - targetMs) <= 5000) score += 2;
      if (c.source === 'topCard') score += 1;
      if (c.source === 'shelf') score += 1; // shelf items carry metadata; sweep ids don't
      score -= idx * 0.001; // stable ordering
      return { c, score };
    });
    scored.sort((x, y) => y.score - x.score);
    return scored.map((s) => s.c);
  }
}

function findKey(node, key) {
  if (node === null || typeof node !== 'object') return null;
  if (Array.isArray(node)) {
    for (const item of node) { const hit = findKey(item, key); if (hit !== null) return hit; }
    return null;
  }
  if (Object.prototype.hasOwnProperty.call(node, key)) return node[key];
  for (const k of Object.keys(node)) { const hit = findKey(node[k], key); if (hit !== null) return hit; }
  return null;
}

function runsText(node) {
  if (!node) return '';
  if (typeof node === 'string') return node;
  if (Array.isArray(node.runs)) return node.runs.map((r) => r?.text || '').join('');
  return node?.text || '';
}

function norm(s) {
  return String(s || '').toLowerCase().replace(/[^a-z0-9\s]/g, ' ').replace(/\s+/g, ' ').trim();
}

function parseDurationMs(sub) {
  const m = String(sub || '').match(/(\d+):(\d{2})/);
  if (!m) return null;
  return ((+m[1]) * 60 + (+m[2])) * 1000;
}
