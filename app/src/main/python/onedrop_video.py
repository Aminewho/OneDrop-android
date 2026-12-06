"""
Instagram reels and YouTube videos downloaded to practise with (video/VideoDownloadService.kt),
with yt-dlp, as the test before the feature showed works (README.md: "Next: practising Instagram
and YouTube videos", bench_video.py):

- one yt-dlp call reads the page and downloads: the formats are chosen by a function given as
  `format`, between the two, in the same session (YouTube refuses its file addresses, 403, to a
  later one);
- the best up to 720p on the short side (an upright reel is 720x1280), a plain file before one in
  pieces (HLS: on YouTube another client's, refused more often);
- video and sound are each their own file, as both sites serve them: nothing is joined (no ffmpeg
  on Android), the player plays the two together. A file with both is taken if it's as good.
"""

import json
import os

import yt_dlp

_COMMON = {
    "quiet": True,
    "no_warnings": True,
    "noprogress": True,
    # Some networks advertise IPv6 without routing it (see server.py): force IPv4.
    "source_address": "0.0.0.0",
    "socket_timeout": 15,
}

MAX_SHORT_SIDE = 720
# Ties broken in this order: the codecs every Android phone decodes in hardware first.
_CODEC_RANK = {"avc1": 3, "h264": 3, "vp9": 2, "vp09": 2, "av01": 1}


def _has_video(f):
    return f.get("vcodec") not in (None, "none")


def _has_audio(f):
    # Both sites say "none" for a stream without sound; unknown (None) counts as sound.
    return f.get("acodec") != "none"


def _short_side(f):
    sides = [s for s in (f.get("width"), f.get("height")) if s]
    return min(sides) if sides else 0


def _video_key(f):
    codec = (f.get("vcodec") or "").split(".")[0].lower()
    direct = f.get("protocol") in ("https", "http")
    return (_short_side(f), direct, _CODEC_RANK.get(codec, 0), f.get("tbr") or 0)


def _audio_key(f):
    # AAC before Opus at a like bitrate: Android decodes it quickly for the waveform (Peaks.kt).
    aac = (f.get("acodec") or "").startswith("mp4a")
    direct = f.get("protocol") in ("https", "http")
    return (direct, aac, f.get("abr") or f.get("tbr") or 0)


def _choose(formats):
    video = [f for f in formats if _has_video(f)]
    both = [f for f in video if _has_audio(f)]
    video_only = [f for f in video if not _has_audio(f)]
    audio_only = [f for f in formats if not _has_video(f) and _has_audio(f)]

    def fits(fs):
        return [f for f in fs if 0 < _short_side(f) <= MAX_SHORT_SIDE] or [f for f in fs if _short_side(f) == 0]

    best_both = max(fits(both), key=_video_key, default=None)
    best_video = max(fits(video_only), key=_video_key, default=None)
    best_audio = max(audio_only, key=_audio_key, default=None)
    if best_both and (not best_video or not best_audio or _short_side(best_both) >= _short_side(best_video)):
        return [best_both]
    if best_video and best_audio:
        return [best_video, best_audio]
    if best_video:
        return [best_video]  # a video without sound: still something to watch
    return []


def download(url, out_dir, progress=None, verify=True):
    """Downloads the video at `url` into out_dir; progress.invoke(percent) as it goes (throwing
    there stops it). Returns JSON: the video's details and its file(s)."""
    chosen = []
    done_bytes = {}

    def select(ctx):
        picked = _choose(ctx["formats"])
        if not picked:
            raise yt_dlp.utils.DownloadError("no video in a format the phone can play")
        chosen.extend(picked)
        yield from picked

    def hook(d):
        if progress is None or d.get("status") not in ("downloading", "finished"):
            return
        # The video file is most of the bytes: it counts for 90 %, the sound for the rest.
        fid = (d.get("info_dict") or {}).get("format_id")
        total = d.get("total_bytes") or d.get("total_bytes_estimate") or 0
        part = 1.0 if d.get("status") == "finished" else (d.get("downloaded_bytes", 0) / total if total else 0.0)
        done_bytes[fid] = min(1.0, part)
        if len(chosen) <= 1:
            overall = done_bytes.get(fid, 0.0)
        else:
            weights = {chosen[0]["format_id"]: 0.9, chosen[1]["format_id"]: 0.1}
            overall = sum(weights.get(k, 0) * v for k, v in done_bytes.items())
        progress.invoke(100.0 * overall)

    def retry_pause(n):
        # yt-dlp asks this before each retry (a server refusing: 503): no progress comes then, so a
        # cancel is seen here (progress.check throws). No pause, as yt-dlp's default.
        if progress is not None:
            progress.check()
        return 0

    opts = dict(
        _COMMON,
        format=select,
        outtmpl=os.path.join(out_dir, "%(format_id)s.%(ext)s"),
        nopart=True,
        restrictfilenames=True,
        progress_hooks=[hook],
        retry_sleep_functions={"http": retry_pause, "fragment": retry_pause, "extractor": retry_pause},
        # A post of several videos: its first only.
        playlist_items="1",
    )
    if not verify:
        opts["nocheckcertificate"] = True
    with yt_dlp.YoutubeDL(opts) as ydl:
        info = ydl.extract_info(url, download=True)
        if info.get("_type") == "playlist":
            info = next(e for e in info.get("entries") or [] if e)
        written = {d.get("format_id"): d.get("filepath") for d in info.get("requested_downloads") or []}
        files = [written.get(f["format_id"]) or ydl.prepare_filename(dict(info, **f)) for f in chosen]
    missing = [p for p in files if not p or not os.path.isfile(p)]
    if missing:
        raise yt_dlp.utils.DownloadError(f"{len(missing)} file(s) missing after the download")

    video = next((p for p, f in zip(files, chosen) if _has_video(f)), None)
    audio = next((p for p, f in zip(files, chosen) if not _has_video(f)), None)
    return json.dumps({
        "id": info.get("id"),
        "site": info.get("extractor_key"),
        "title": info.get("title"),
        "uploader": info.get("channel") or info.get("uploader"),
        "uploaderId": info.get("uploader_id"),
        "description": info.get("description"),
        "duration": info.get("duration"),
        "thumbnail": info.get("thumbnail"),
        "video": video,
        "audio": audio,
    })
