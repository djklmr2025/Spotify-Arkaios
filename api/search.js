// Vercel Serverless Function: Multi-API music search independent of local NAS/daemon
// Sources: Audius (320k full audio), TIDAL/Deezer Hi-Fi metadata + preview, Jamendo Hi-Fi, iTunes

const AUDIUS_APP_NAME = 'ArkaiosTify';
const JAMENDO_CLIENT_ID = process.env.JAMENDO_CLIENT_ID || '56d30c95';

function formatDuration(seconds) {
  const s = Math.max(0, Math.round(Number(seconds) || 0));
  if (!s) return '3:30';
  const m = Math.floor(s / 60);
  const rem = s % 60;
  return `${m}:${rem < 10 ? '0' : ''}${rem}`;
}

async function fetchJsonWithTimeout(url, timeoutMs = 4500, headers = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      signal: controller.signal,
      headers: {
        'User-Agent': 'Spotify-Arkaios/2.1.3',
        Accept: 'application/json',
        ...headers,
      },
    });
    if (!res.ok) return null;
    return await res.json();
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

async function searchAudius(query, limit = 15) {
  const url = `https://discoveryprovider.audius.co/v1/tracks/search?query=${encodeURIComponent(query)}&app_name=${AUDIUS_APP_NAME}`;
  const json = await fetchJsonWithTimeout(url);
  const data = Array.isArray(json?.data) ? json.data : [];
  return data.slice(0, limit).map((item) => {
    const id = String(item.id || '').trim();
    if (!id) return null;
    const streamUrl = `https://discoveryprovider.audius.co/v1/tracks/${encodeURIComponent(id)}/stream?app_name=${AUDIUS_APP_NAME}`;
    const cover = item.artwork?.['480x480'] || item.artwork?.['1000x1000'] || item.artwork?.['150x150'] || 'cd_cover.svg';
    return {
      id: `aud_${id}`,
      title: item.title || 'Audius Track',
      artist: item.user?.name || 'Artista Audius',
      album: 'Audius 320kbps',
      cover,
      duration: formatDuration(item.duration),
      durationSec: Number(item.duration) || 0,
      streamUrl,
      url: streamUrl,
      format: 'MP3 320k',
      genre: item.genre || 'Audius',
      source: 'AUDIUS',
      fullTrack: true,
    };
  }).filter(Boolean);
}

async function searchTidalDeezer(query, limit = 15) {
  const url = `https://api.deezer.com/search?q=${encodeURIComponent(query)}&limit=${limit}`;
  const json = await fetchJsonWithTimeout(url);
  const data = Array.isArray(json?.data) ? json.data : [];
  return data.map((item) => {
    const id = String(item.id || '').trim();
    if (!id) return null;
    const preview = String(item.preview || '').trim();
    return {
      id: `tidal_${id}`,
      title: item.title || 'Track',
      artist: item.artist?.name || 'Artista',
      album: item.album?.title || 'TIDAL / Deezer Hi-Fi',
      cover: item.album?.cover_big || item.album?.cover_medium || 'cd_cover.svg',
      duration: formatDuration(item.duration),
      durationSec: Number(item.duration) || 0,
      streamUrl: preview,
      url: item.link || preview,
      format: 'Hi-Fi',
      genre: 'TIDAL / Deezer',
      source: 'TIDAL',
      fullTrack: false,
      isPreview: Boolean(preview),
    };
  }).filter(Boolean);
}

async function searchJamendo(query, limit = 12) {
  const url = `https://api.jamendo.com/v3.0/tracks/?client_id=${encodeURIComponent(JAMENDO_CLIENT_ID)}&format=json&limit=${limit}&search=${encodeURIComponent(query)}&audioformat=mp32`;
  const json = await fetchJsonWithTimeout(url);
  const data = Array.isArray(json?.results) ? json.results : [];
  return data.map((item) => {
    const id = String(item.id || '').trim();
    const audio = String(item.audio || '').trim();
    if (!id || !audio) return null;
    return {
      id: `jam_${id}`,
      title: item.name || 'Jamendo Track',
      artist: item.artist_name || 'Jamendo Artist',
      album: item.album_name || 'Jamendo Hi-Fi',
      cover: item.album_image || item.image || 'cd_cover.svg',
      duration: formatDuration(item.duration),
      durationSec: Number(item.duration) || 0,
      streamUrl: audio,
      url: item.shareurl || audio,
      format: 'MP3 HQ',
      genre: 'Jamendo Hi-Fi',
      source: 'JAMENDO',
      fullTrack: true,
    };
  }).filter(Boolean);
}

async function searchItunes(query, limit = 12) {
  const url = `https://itunes.apple.com/search?term=${encodeURIComponent(query)}&media=music&limit=${limit}`;
  const json = await fetchJsonWithTimeout(url);
  const data = Array.isArray(json?.results) ? json.results : [];
  return data.map((item) => {
    const id = String(item.trackId || item.collectionId || '').trim();
    if (!id) return null;
    const preview = String(item.previewUrl || '').trim();
    const cover = item.artworkUrl100
      ? String(item.artworkUrl100).replace('100x100bb', '600x600bb')
      : 'cd_cover.svg';
    return {
      id: `itu_${id}`,
      title: item.trackName || item.collectionName || 'Track',
      artist: item.artistName || 'Artista',
      album: item.collectionName || 'Catálogo Global',
      cover,
      duration: formatDuration((Number(item.trackTimeMillis) || 0) / 1000),
      durationSec: Math.round((Number(item.trackTimeMillis) || 0) / 1000),
      streamUrl: preview,
      url: item.trackViewUrl || preview,
      format: 'AAC HQ',
      genre: item.primaryGenreName || 'Global',
      source: 'ITUNES',
      fullTrack: false,
      isPreview: Boolean(preview),
    };
  }).filter(Boolean);
}

export default async function handler(req, res) {
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Methods', 'GET, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Accept');
  res.setHeader('Cache-Control', 'public, s-maxage=120, stale-while-revalidate=300');

  if (req.method === 'OPTIONS') {
    return res.status(204).end();
  }

  const query = String(req.query?.q || '').trim();
  const source = String(req.query?.source || 'ALL').trim().toUpperCase();

  if (!query) {
    return res.status(400).json({
      ok: false,
      error: 'Falta el parámetro q para buscar música.',
      results: [],
    });
  }

  const tasks = [];
  if (source === 'ALL' || source === 'AUDIUS') {
    tasks.push(['AUDIUS', searchAudius(query, source === 'ALL' ? 12 : 20)]);
  }
  if (source === 'ALL' || source === 'TIDAL' || source === 'DEEZER') {
    tasks.push(['TIDAL', searchTidalDeezer(query, source === 'ALL' ? 12 : 20)]);
  }
  if (source === 'ALL' || source === 'JAMENDO') {
    tasks.push(['JAMENDO', searchJamendo(query, source === 'ALL' ? 10 : 20)]);
  }
  if (source === 'ALL' || source === 'ITUNES' || source === 'YT') {
    tasks.push(['ITUNES', searchItunes(query, source === 'ALL' ? 10 : 20)]);
  }

  const settled = await Promise.all(
    tasks.map(async ([name, promise]) => {
      const items = await promise;
      return { name, items };
    })
  );

  const sourcesSummary = {};
  const combined = [];
  const seen = new Set();

  for (const { name, items } of settled) {
    sourcesSummary[name] = items.length;
    for (const track of items) {
      const key = `${track.title.toLowerCase().trim()}__${track.artist.toLowerCase().trim()}__${track.source}`;
      if (!seen.has(key)) {
        seen.add(key);
        combined.push(track);
      }
    }
  }

  return res.status(200).json({
    ok: true,
    query,
    sourceFilter: source,
    count: combined.length,
    sources: sourcesSummary,
    results: combined,
  });
}
