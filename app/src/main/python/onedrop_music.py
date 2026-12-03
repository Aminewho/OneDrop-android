"""
The music catalog for the Android app: YouTube Music, through ytmusicapi, without an account.

Every function returns JSON in the app's own shapes (below), so the Kotlin side never depends on
ytmusicapi's dictionaries, which change from one version to the next:

  song     {type: "song"|"video", id, title, artists: [{id, name}], album: {id, name}|null,
            duration (seconds)|null, thumbnail|null, explicit}
  artist   {type: "artist", id, name, thumbnail|null, subtitle|null}
  album    {type: "album", id, title, artists, year|null, kind ("Album", "Single", "EP"...),
            thumbnail|null, playlistId|null, explicit}
  playlist {type: "playlist", id, title, subtitle|null, thumbnail|null}

Songs are YouTube videos: their id is the video id that yt-dlp streams or downloads
(onedrop_yt.py). "song" is the official audio (YouTube Music's ATV), "video" a music video.
"""

import json
import re
import threading

from ytmusicapi import YTMusic

_lock = threading.Lock()
_client = None


def _yt():
    global _client
    with _lock:
        if _client is None:
            _client = YTMusic(language="en")
        return _client


# Google's image servers take the size in the address: "...=w120-h120-l90-rj".
_SIZE = re.compile(r"=w\d+-h\d+")


def _thumbnail(thumbnails, size=544):
    """The largest picture; square ones from Google's image servers asked at [size] pixels."""
    if not thumbnails:
        return None
    if isinstance(thumbnails, dict):
        thumbnails = thumbnails.get("thumbnails") or []
    best = max(thumbnails, key=lambda t: t.get("width") or 0)
    url = best.get("url")
    if not url:
        return None
    if url.startswith("//"):
        url = "https:" + url
    if (best.get("width") or 0) == (best.get("height") or 0) and _SIZE.search(url):
        url = _SIZE.sub(f"=w{size}-h{size}", url, count=1)
    return url


def _banner(thumbnails):
    """An artist's wide picture, about 1440 pixels wide (the largest are 2880)."""
    if not thumbnails:
        return None
    fitting = [t for t in thumbnails if (t.get("width") or 0) <= 1440]
    best = max(fitting or thumbnails, key=lambda t: t.get("width") or 0)
    return best.get("url")


def _artists(items):
    out = []
    for a in items or []:
        name = a.get("name")
        if name:
            out.append({"id": a.get("id"), "name": name})
    return out


def _seconds(text):
    """ "3:58" or "1:02:03" → seconds."""
    if not text or not isinstance(text, str):
        return None
    try:
        total = 0
        for part in text.split(":"):
            total = total * 60 + int(part)
        return total
    except ValueError:
        return None


def song(r, album=None, thumbnail=None):
    """A song from any of ytmusicapi's lists (search, artist, album, playlist, radio, related)."""
    video_id = r.get("videoId")
    if not video_id:
        return None
    if r.get("isAvailable") is False:
        return None
    alb = r.get("album")
    if isinstance(alb, dict) and alb.get("name"):
        alb = {"id": alb.get("id"), "name": alb.get("name")}
    else:
        alb = album
    duration = r.get("duration_seconds")
    if duration is None:
        duration = _seconds(r.get("duration") or r.get("length"))
    kind = r.get("videoType")
    return {
        "type": "song" if kind in (None, "MUSIC_VIDEO_TYPE_ATV") else "video",
        "id": video_id,
        "title": r.get("title") or video_id,
        "artists": _artists(r.get("artists")),
        "album": alb,
        "duration": duration,
        "thumbnail": _thumbnail(r.get("thumbnails") or r.get("thumbnail")) or thumbnail,
        "explicit": bool(r.get("isExplicit")),
    }


def artist(r):
    browse_id = r.get("browseId") or (r.get("artists") or [{}])[0].get("id")
    name = r.get("artist") or r.get("title") or (r.get("artists") or [{}])[0].get("name")
    if not browse_id or not name:
        return None
    return {
        "type": "artist",
        "id": browse_id,
        "name": name,
        "thumbnail": _thumbnail(r.get("thumbnails")),
        "subtitle": r.get("subscribers"),
    }


def album(r, artists=None):
    browse_id = r.get("browseId")
    if not browse_id:
        return None
    return {
        "type": "album",
        "id": browse_id,
        "title": r.get("title") or "",
        "artists": _artists(r.get("artists")) or artists or [],
        "year": r.get("year"),
        "kind": r.get("type") or "Album",
        "thumbnail": _thumbnail(r.get("thumbnails")),
        "playlistId": r.get("audioPlaylistId") or r.get("playlistId"),
        "explicit": bool(r.get("isExplicit")),
    }


def _playlist_id(r):
    pid = r.get("playlistId") or r.get("browseId")
    if pid and pid.startswith("VL"):
        pid = pid[2:]
    return pid


def playlist(r):
    pid = _playlist_id(r)
    if not pid:
        return None
    subtitle = r.get("author") if isinstance(r.get("author"), str) else None
    if subtitle is None:
        subtitle = r.get("description")
    return {
        "type": "playlist",
        "id": pid,
        "title": r.get("title") or "",
        "subtitle": subtitle,
        "thumbnail": _thumbnail(r.get("thumbnails")),
    }


def _item(r):
    """A search or shelf item of any kind."""
    kind = r.get("resultType")
    if kind is None:
        if r.get("videoId"):
            kind = "song"
        elif r.get("subscribers") is not None or (r.get("browseId") or "").startswith("UC"):
            kind = "artist"
        elif (r.get("browseId") or "").startswith("MPRE"):
            kind = "album"
        elif r.get("playlistId") or r.get("browseId"):
            kind = "playlist"
    if kind in ("song", "video"):
        return song(r)
    if kind == "artist":
        return artist(r)
    if kind in ("album", "single", "ep"):
        return album(r)
    if kind == "playlist":
        return playlist(r)
    return None


def _items(rows, limit=None):
    out = [x for x in (_item(r) for r in rows or []) if x]
    return out[:limit] if limit else out


def _dumps(value):
    return json.dumps(value, ensure_ascii=False)


# ---- calls ------------------------------------------------------------------------------------

_FILTERS = {"songs", "videos", "artists", "albums", "playlists"}


def search(query, kind="all", limit=20):
    """kind "all": {top, items} (YouTube Music's mixed results); else a list of that kind."""
    yt = _yt()
    if kind in _FILTERS:
        rows = yt.search(query, filter=kind, limit=int(limit))
        if kind == "playlists":
            # Community playlists first, then YouTube Music's own (featured).
            rows = rows + yt.search(query, filter="featured_playlists", limit=10)
        return _dumps(_items(rows))
    rows = yt.search(query, limit=int(limit))
    top = None
    rest = []
    for r in rows:
        x = _item(r)
        if x is None:
            continue
        if top is None and r.get("category") == "Top result":
            top = x
        else:
            rest.append(x)
    return _dumps({"top": top, "items": rest})


def suggestions(query):
    return _dumps(_yt().get_search_suggestions(query)[:8])


def artist_page(browse_id):
    a = _yt().get_artist(browse_id)
    me = [{"id": browse_id, "name": a.get("name")}]

    def section(key, fn):
        s = a.get(key) or {}
        return [x for x in (fn(r) for r in s.get("results") or []) if x], s

    songs, songs_section = section("songs", song)
    albums, albums_section = section("albums", lambda r: album(r, me))
    singles, singles_section = section("singles", lambda r: album(r, me))
    related, _ = section("related", artist)
    songs_playlist = songs_section.get("browseId")
    if songs_playlist and songs_playlist.startswith("VL"):
        songs_playlist = songs_playlist[2:]

    def more(s):
        if s.get("browseId") and s.get("params"):
            return {"browseId": s["browseId"], "params": s["params"]}
        return None

    return _dumps({
        "id": browse_id,
        "name": a.get("name") or "",
        "banner": _banner(a.get("thumbnails")),
        "thumbnail": _thumbnail(a.get("thumbnails")),
        "subscribers": a.get("subscribers"),
        "monthlyListeners": a.get("monthlyListeners"),
        "description": a.get("description"),
        "radioId": a.get("radioId"),
        "shuffleId": a.get("shuffleId"),
        "songsPlaylistId": songs_playlist,
        "songs": songs,
        "albums": albums,
        "singles": singles,
        "related": related,
        "moreAlbums": more(albums_section),
        "moreSingles": more(singles_section),
    })


def artist_albums(browse_id, params, artist_id=None, artist_name=None):
    me = [{"id": artist_id, "name": artist_name}] if artist_name else []
    rows = _yt().get_artist_albums(browse_id, params)
    return _dumps([x for x in (album(r, me) for r in rows) if x])


def album_page(browse_id):
    a = _yt().get_album(browse_id)
    cover = _thumbnail(a.get("thumbnails"))
    ref = {"id": browse_id, "name": a.get("title")}
    artists = _artists(a.get("artists"))
    tracks = []
    for r in a.get("tracks") or []:
        s = song(r, album=ref, thumbnail=cover)
        if s:
            s["album"] = ref
            if not s["thumbnail"]:
                s["thumbnail"] = cover
            if not s["artists"]:
                s["artists"] = artists
            tracks.append(s)
    return _dumps({
        "id": browse_id,
        "title": a.get("title") or "",
        "kind": a.get("type") or "Album",
        "year": a.get("year"),
        "artists": artists,
        "thumbnail": cover,
        "playlistId": a.get("audioPlaylistId"),
        "duration": a.get("duration_seconds"),
        "explicit": bool(a.get("isExplicit")),
        "tracks": tracks,
        "related": [x for x in (album(r) for r in a.get("related_recommendations") or []) if x],
    })


def playlist_page(playlist_id, limit=300):
    p = _yt().get_playlist(playlist_id, limit=int(limit))
    author = p.get("author")
    return _dumps({
        "id": playlist_id,
        "title": p.get("title") or "",
        "author": author.get("name") if isinstance(author, dict) else author,
        "description": p.get("description"),
        "thumbnail": _thumbnail(p.get("thumbnails")),
        "count": p.get("trackCount"),
        "tracks": [x for x in (song(r) for r in p.get("tracks") or []) if x],
    })


def radio(video_id=None, playlist_id=None, limit=50):
    """YouTube Music's radio: songs like [video_id] (or an artist's radio playlist)."""
    if video_id:
        w = _yt().get_watch_playlist(videoId=video_id, playlistId=playlist_id, radio=True, limit=int(limit))
    else:
        w = _yt().get_watch_playlist(playlistId=playlist_id, limit=int(limit))
    return _dumps({
        "tracks": [x for x in (song(r) for r in w.get("tracks") or []) if x],
        "related": w.get("related"),
    })


def related(browse_id):
    """A song's "related" tab: {songs, playlists, artists}."""
    out = {"songs": [], "playlists": [], "artists": []}
    for section in _yt().get_song_related(browse_id) or []:
        contents = section.get("contents")
        if not isinstance(contents, list):
            continue
        title = (section.get("title") or "").lower()
        if "like" in title:
            out["songs"] += [x for x in (song(r) for r in contents) if x]
        elif "playlist" in title:
            out["playlists"] += [x for x in (playlist(r) for r in contents) if x]
        elif "artist" in title:
            out["artists"] += [x for x in (artist(r) for r in contents) if x]
    return _dumps(out)


def home(limit=6):
    """YouTube Music's home without an account: shelves of playlists, songs, albums."""
    shelves = []
    for s in _yt().get_home(limit=int(limit)) or []:
        contents = s.get("contents")
        if not isinstance(contents, list):
            continue
        items = _items(contents, 20)
        if items:
            shelves.append({"title": s.get("title") or "", "items": items})
    return _dumps(shelves)


def moods():
    """Moods and genres, for Search's "Browse all": [{group, title, params}]."""
    out = []
    for group, entries in (_yt().get_mood_categories() or {}).items():
        for e in entries:
            out.append({"group": group, "title": e.get("title"), "params": e.get("params")})
    return _dumps(out)


def mood_playlists(params, limit=60):
    return _dumps(_items(_yt().get_mood_playlists(params), int(limit)))


def loudness(video_id):
    """YouTube's loudness of a song in dB (its own players lower the volume by that much, to about
    -14 LUFS, as Spotify does); None if unknown. Measured 2026-12-03: Cairokee's songs are mastered
    at -10 LUFS and given -3.2 dB."""
    data = _yt().get_song(video_id) or {}
    for f in (data.get("streamingData") or {}).get("adaptiveFormats") or []:
        if "audio" in (f.get("mimeType") or "") and f.get("loudnessDb") is not None:
            return float(f["loudnessDb"])
    return None


def chart_artists(country="ZZ"):
    """The most played artists of a country (YouTube Music's charts; "ZZ": the world). Not every
    country has charts (Tunisia doesn't: it gets the world's)."""
    charts = _yt().get_charts(country=country) or {}
    rows = charts.get("artists") or []
    if isinstance(rows, dict):
        rows = rows.get("items") or []
    return _dumps([x for x in (artist(r) for r in rows) if x])
