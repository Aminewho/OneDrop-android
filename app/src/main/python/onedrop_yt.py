"""
YouTube search and audio download for the Android app, with yt-dlp.

The same calls as the desktop helper (OneDrop/tools/server.py), without the
web server around them, and with three differences:
- no ffmpeg: the audio is kept as YouTube serves it (Opus in WebM, or AAC in
  M4A), which Android's own decoders read;
- yt-dlp chooses the YouTube clients (see download());
- certificates are checked: the desktop turns that off for PCs whose antivirus
  re-signs HTTPS, which phones don't have.
"""

import json
import os
import re
from concurrent.futures import ThreadPoolExecutor

import yt_dlp

# A pasted link (watch, youtu.be, shorts, embed, live) or a bare 11-character id: that video, not
# a search for the text (as the desktop's Videos page).
_LINK = re.compile(r"(?:youtube\.com/(?:watch\?(?:.*&)?v=|shorts/|embed/|live/)|youtu\.be/)([A-Za-z0-9_-]{11})")
_ID = re.compile(r"^[A-Za-z0-9_-]{11}$")

_COMMON = {
    "quiet": True,
    "no_warnings": True,
    # Some networks advertise IPv6 without routing it (see server.py): force IPv4.
    "source_address": "0.0.0.0",
    # A server that stops answering fails the call instead of hanging it. (A name
    # lookup that never answers isn't covered: the caller needs its own watchdog.)
    "socket_timeout": 15,
}


def version():
    return yt_dlp.version.__version__


def _options(verify, **extra):
    opts = dict(_COMMON, **extra)
    if not verify:
        # Tests only: the emulator on a PC whose antivirus re-signs HTTPS.
        opts["nocheckcertificate"] = True
    return opts


def _result(entry):
    return {
        "videoId": entry.get("id"),
        "title": entry.get("title"),
        "channelTitle": entry.get("uploader") or entry.get("channel"),
        "duration": entry.get("duration"),
        "viewCount": entry.get("view_count"),
    }


def search(query, max_results=5, verify=True):
    opts = _options(verify, extract_flat="in_playlist", skip_download=True)
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(f"ytsearch{int(max_results)}:{query}", download=False)
    return json.dumps([_result(e) for e in info.get("entries") or [] if e])


def lookup(text, max_results=10, verify=True):
    """A link or an id: that one video; anything else: a search."""
    text = (text or "").strip()
    match = _LINK.search(text)
    video = match.group(1) if match else (text if _ID.match(text) else None)
    if video is None:
        return search(text, max_results, verify)
    opts = _options(verify, skip_download=True)
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(f"https://www.youtube.com/watch?v={video}", download=False, process=False)
    return json.dumps([_result(info)])


_pool = ThreadPoolExecutor(max_workers=2)


def _loudness_later(video_id):
    """YouTube Music's loudness of the song (onedrop_music.loudness), asked while yt-dlp works."""
    import onedrop_music

    return _pool.submit(onedrop_music.loudness, video_id)


def _loudness_now(future):
    try:
        return future.result(timeout=10)
    except Exception:  # unknown: the player leaves the volume as it is
        return None


def stream(video_id, verify=True):
    """Where to listen to the video's audio without downloading it first: the same format download()
    takes, its address (valid a few hours), the HTTP headers to send with it, and its loudness."""
    loud = _loudness_later(video_id)
    opts = _options(verify, format="bestaudio/best", skip_download=True)
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(f"https://www.youtube.com/watch?v={video_id}", download=False)
    return json.dumps({
        "url": info.get("url"),
        "headers": info.get("http_headers") or {},
        "ext": info.get("ext"),
        "duration": info.get("duration"),
        "title": info.get("title"),
        "abr": info.get("abr"),
        "loudness": _loudness_now(loud),
    })


def download(video_id, out_dir, progress=None, verify=True):
    """Downloads the best audio into out_dir/<id>.<ext>; progress(percent) if given."""

    def hook(d):
        if progress is None or d.get("status") != "downloading":
            return
        total = d.get("total_bytes") or d.get("total_bytes_estimate")
        if total:
            progress.invoke(min(100.0, 100.0 * d.get("downloaded_bytes", 0) / total))

    loud = _loudness_later(video_id)
    opts = _options(
        verify,
        format="bestaudio/best",
        outtmpl=os.path.join(out_dir, "%(id)s.%(ext)s"),
        nopart=True,
        restrictfilenames=True,
        # No player_client override: yt-dlp's default clients are the ones its
        # maintainers keep working. Checked on 2026-11-24 with yt-dlp
        # 2026.10.26: the desktop's ["android", "web"] only gets format 18 (a
        # 360p video with ~96 kb/s AAC), the defaults get audio-only Opus at
        # ~147 kb/s (format 251), without a JavaScript runtime.
        progress_hooks=[hook],
    )
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(f"https://www.youtube.com/watch?v={video_id}", download=True)
        path = ydl.prepare_filename(info)
    return json.dumps({
        "path": path,
        "ext": info.get("ext"),
        "acodec": info.get("acodec"),
        "abr": info.get("abr"),
        "duration": info.get("duration"),
        "title": info.get("title"),
        "loudness": _loudness_now(loud),
    })
